(ns jolt.spike.ansatz-window-oracle
  "Strict, reproducible Ansatz proof/oracle spike for byte-window geometry.

  This is JVM development tooling. It proves a pure natural-number model and
  emits portable EDN; it is not a compiler or an executable extraction into
  Jolt."
  (:require [ansatz.core :as a]
            [ansatz.export.parser :as parser]
            [ansatz.export.replay :as replay]
            [ansatz.kernel.env :as env]
            [ansatz.kernel.expr :as expr]
            [ansatz.kernel.level :as level]
            [ansatz.kernel.name :as kname]
            [ansatz.tactic.instance :as instance]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [ansatz.kernel ConstantInfo ConstantInfo$RecursorRule Env Expr
            Level Name TypeChecker]
           [java.io ByteArrayOutputStream]
           [java.nio.charset StandardCharsets]
           [java.nio.file CopyOption Files StandardCopyOption]
           [java.security MessageDigest]
           [java.util ArrayDeque IdentityHashMap Properties]
           [java.util.zip GZIPInputStream]))

(def ^:private ansatz-coordinate 'org.replikativ/ansatz)
(def ^:private ansatz-version "0.2.75")
(def ^:private clojure-runtime-version "1.12.2")
(def ^:private ansatz-source-commit
  "d58b619b18f66c5cc05f684043e3d8978c568d81")
(def ^:private ansatz-jar-sha256
  "c07f00e04e842d8c34d042e8c272020ffea55ae9cf2bf806717290c071e400db")
(def ^:private init-resource "ansatz/init-medium.ndjson.gz")
(def ^:private init-resource-sha256
  "510395fdd65ece3e7aa3f62549071da6a3ea0136c6fcd279697172797914c60f")
(def ^:private replay-fuel 20000000)
(def ^:private proof-fuel 80000000)
(def ^:private large-stack-bytes (* 64 1024 1024))
(def ^:private capacity-max 16)
(def ^:private expected-parent-count 969)
(def ^:private expected-slice-count 20349)

(def ^:private definition-names
  ["jolt-window-child-offset"
   "jolt-window-child-length"])

(def ^:private theorem-names
  ["jolt-window-slice-end-preserved"
   "jolt-window-slice-contained"])

(def ^:private closure-roots
  (vec (concat definition-names theorem-names)))

(def ^:private rejected-inequality-root "Nat.add_sub_of_le")
(def ^:private expected-rejected-path
  ["Nat.add_sub_of_le" "eq_self" "eq_true" "propext"])

(def ^:private corpus-file
  (io/file "resources" "byte-window-slices-v1.edn"))
(def ^:private closure-file
  (io/file "resources" "proof-closure-v1.edn"))
(def ^:private manifest-file
  (io/file "provenance.edn"))

(defn- fail!
  ([message]
   (fail! message {}))
  ([message data]
   (throw (ex-info message (assoc data :type ::verification-failed)))))

(defn- require= [expected actual label]
  (when-not (= expected actual)
    (fail! (str label " mismatch")
           {:label label :expected expected :actual actual}))
  actual)

(defn- bytes->hex [bytes]
  (apply str
         (map #(format "%02x" (bit-and (int %) 0xff))
              bytes)))

(defn- sha256-bytes [bytes]
  (bytes->hex (.digest (MessageDigest/getInstance "SHA-256") bytes)))

(defn- utf8-bytes [text]
  (.getBytes ^String text StandardCharsets/UTF_8))

(defn- sha256-text [text]
  (sha256-bytes (utf8-bytes text)))

(declare canonical-name)

(defn- canonical-label [value]
  (cond
    (nil? value)
    [:nil]

    (instance? Name value)
    [:name (canonical-name value)]

    (string? value)
    [:string value]

    (keyword? value)
    [:keyword (namespace value) (name value)]

    (symbol? value)
    [:symbol (namespace value) (name value)]

    (char? value)
    [:character (int value)]

    (boolean? value)
    [:boolean value]

    (integer? value)
    [:integer (.getName (class value)) (str value)]

    :else
    (fail! "unsupported object in canonical proof-root encoding"
           {:class (some-> value class .getName)
            :value (pr-str value)})))

(defn- canonical-name [^Name value]
  (cond
    (nil? value)
    [:nil]

    (kname/anonymous? value)
    [:anonymous]

    (kname/str-name? value)
    [:str
     (canonical-name (kname/name-prefix value))
     (kname/name-component value)]

    (kname/num-name? value)
    [:num
     (canonical-name (kname/name-prefix value))
     (long (kname/name-component value))]

    :else
    (fail! "unsupported Ansatz name form in proof root"
           {:value (pr-str value)})))

(defn- canonical-level [^Level value]
  (case (level/tag value)
    :zero [:zero]
    :succ [:succ (canonical-level (level/succ-pred value))]
    :max [:max
          (canonical-level (level/max-lhs value))
          (canonical-level (level/max-rhs value))]
    :imax [:imax
           (canonical-level (level/imax-lhs value))
           (canonical-level (level/imax-rhs value))]
    :param [:param (canonical-label (level/param-name value))]
    :mvar (fail! "universe metavariable is forbidden in a proof-root declaration"
                 {:id (long (level/mvar-id value))})
    (fail! "unsupported Ansatz universe level in proof root"
           {:value (str value)})))

(defn- canonical-expression [^Expr value]
  (when-not value
    (fail! "proof-root expression is absent"))
  (case (expr/tag value)
    :bvar [:bvar (long (expr/bvar-idx value))]
    :sort [:sort (canonical-level (expr/sort-level value))]
    :const [:const
            (canonical-name (expr/const-name value))
            (mapv canonical-level (expr/const-levels value))]
    :app [:app
          (canonical-expression (expr/app-fn value))
          (canonical-expression (expr/app-arg value))]
    :lam [:lam
          (canonical-label (expr/lam-name value))
          (canonical-label (expr/lam-info value))
          (canonical-expression (expr/lam-type value))
          (canonical-expression (expr/lam-body value))]
    :forall [:forall
             (canonical-label (expr/forall-name value))
             (canonical-label (expr/forall-info value))
             (canonical-expression (expr/forall-type value))
             (canonical-expression (expr/forall-body value))]
    :let [:let
          (canonical-label (expr/let-name value))
          (canonical-expression (expr/let-type value))
          (canonical-expression (expr/let-value value))
          (canonical-expression (expr/let-body value))]
    :lit-nat [:lit-nat (canonical-label (expr/lit-nat-val value))]
    :lit-str [:lit-str (expr/lit-str-val value)]
    ;; Kernel declarations must be closed. Metadata is definitionally
    ;; transparent, but omitting its arbitrary payload would make this
    ;; provenance encoding non-injective, so fail closed instead.
    :mdata (fail! "metadata expression is unsupported in proof-root encoding")
    :proj [:proj
           (canonical-name (expr/proj-type-name value))
           (long (expr/proj-idx value))
           (canonical-expression (expr/proj-struct value))]
    :fvar (fail! "free variable is forbidden in a proof-root declaration"
                 {:id (long (expr/fvar-id value))})
    :mvar (fail! "metavariable is forbidden in a proof-root declaration"
                 {:id (long (expr/mvar-id value))})
    (fail! "unsupported expression tag in proof-root encoding"
           {:tag (expr/tag value)})))

(defn- full-expression-sha256 [^Expr expression]
  (sha256-text
   (pr-str
    [:jolt.ansatz/canonical-proof-root-expression-v1
     (canonical-expression expression)])))

(defn- assert-expression-encoding-controls! []
  (let [nat-type (expr/const' (kname/from-string "Nat") [])
        hash-of full-expression-sha256]
    (when (= (hash-of (expr/lit-str "a"))
             (hash-of (expr/lit-str "b")))
      (fail! "proof-root encoding erased string literal contents"))
    (when (= (hash-of (expr/forall' "x" nat-type nat-type :default))
             (hash-of (expr/forall' "x" nat-type nat-type :implicit)))
      (fail! "proof-root encoding erased binder information"))
    (let [rejected?
          (try
            (hash-of (expr/sort' (level/mvar 7)))
            false
            (catch clojure.lang.ExceptionInfo error
              (and (= ::verification-failed (:type (ex-data error)))
                   (= 7 (:id (ex-data error))))))]
      (when-not rejected?
        (fail! "proof-root encoding accepted a universe metavariable")))
    [:binder-information :string-literal-contents :universe-metavariables]))

(defn- read-all-bytes [input]
  (with-open [in (io/input-stream input)
              out (ByteArrayOutputStream.)]
    (.transferTo in out)
    (.toByteArray out)))

(defn- resource-bytes [path]
  (if-let [resource (io/resource path)]
    (read-all-bytes resource)
    (fail! "required classpath resource is absent" {:resource path})))

(defn- ansatz-code-source-file []
  (let [source (some-> ansatz.kernel.Env
                       .getProtectionDomain
                       .getCodeSource
                       .getLocation)]
    (when-not source
      (fail! "Ansatz code source is unavailable"))
    (io/file (.toURI source))))

(defn- ansatz-pom-version []
  (let [path "META-INF/maven/org.replikativ/ansatz/pom.properties"
        resource (io/resource path)]
    (when-not resource
      (fail! "Ansatz Maven provenance is absent" {:resource path}))
    (with-open [in (io/input-stream resource)]
      (let [properties (Properties.)]
        (.load properties in)
        (.getProperty properties "version")))))

(defn- verify-ansatz-artifact! []
  (let [source (ansatz-code-source-file)
        source-sha (when (.isFile source)
                     (sha256-bytes (Files/readAllBytes (.toPath source))))
        version (ansatz-pom-version)]
    (require= ansatz-version version "Ansatz Maven version")
    (when-not source-sha
      (fail! "Ansatz must load from the pinned Maven JAR"
             {:code-source (.getPath source)}))
    (require= ansatz-jar-sha256 source-sha "Ansatz JAR SHA-256")
    {:coordinate ansatz-coordinate
     :version version
     :source-commit ansatz-source-commit
     :jar-sha256 source-sha}))

(defn- run-with-large-stack [f]
  (let [result (promise)
        thread (Thread.
                nil
                (fn []
                  (deliver result
                           (try
                             {:value (f)}
                             (catch Throwable error
                               {:error error}))))
                "jolt-ansatz-strict-replay"
                (long large-stack-bytes))]
    (.start thread)
    (.join thread)
    (let [{:keys [value error]} @result]
      (if error
        (throw error)
        value))))

(defn- replay-error! [result]
  (when (= :error (:status result))
    (fail! "Ansatz declaration verification failed" {:result result})))

(defn- strict-replay
  "Replay the bundled export fail-closed.

  Ansatz 0.2.75's `replay/replay` special-cases Quot declarations by adding
  them directly even when `:verify? true`. This loop intentionally routes every
  Quot declaration through `env/check-constant`, whose Java checker validates
  the four canonical quotient primitives before admission."
  [decls]
  (run-with-large-stack
   (fn []
     (loop [remaining (seq decls)
            current-env (env/empty-env)
            ok 0
            tag-counts (sorted-map)
            quot-validated 0]
       (if-let [^ConstantInfo declaration (first remaining)]
         (cond
           (.isInduct declaration)
           (let [{:keys [members rest]}
                 (replay/collect-inductive-bundle remaining)
                 [next-env results]
                 (replay/replay-inductive-bundle current-env members)]
             (doseq [result results]
               (replay-error! result))
             (recur rest
                    next-env
                    (+ ok (count results))
                    (reduce (fn [counts result]
                              (update counts (:tag result) (fnil inc 0)))
                            tag-counts
                            results)
                    quot-validated))

           (or (.isCtor declaration) (.isRecursor declaration))
           (fail! "inductive bundle member appeared outside its bundle"
                  {:name (.toString (.name declaration))
                   :tag (env/ci-tag declaration)})

           :else
           (let [tag (env/ci-tag declaration)
                 next-env
                 (try
                   ;; In particular, this calls TypeChecker/checkConstant for
                   ;; Quot rather than replay/replay-one's direct add.
                   (env/check-constant current-env declaration replay-fuel)
                   (catch Throwable error
                     (fail! "Ansatz declaration verification failed"
                            {:name (.toString (.name declaration))
                             :tag tag
                             :cause (ex-message error)})))]
             (recur (next remaining)
                    next-env
                    (inc ok)
                    (update tag-counts tag (fnil inc 0))
                    (if (.isQuot declaration)
                      (inc quot-validated)
                      quot-validated))))
         {:env current-env
          :stats {:ok ok
                  :errors 0
                  :total ok
                  :declaration-tags tag-counts
                  :quot-validated quot-validated
                  :quot-validation :type-checker/check-constant}})))))

(defn- load-strict-init! []
  (let [compressed (resource-bytes init-resource)
        resource-sha (sha256-bytes compressed)]
    (require= init-resource-sha256 resource-sha
              "bundled Init resource SHA-256")
    (let [ndjson (with-open [in (GZIPInputStream.
                                 (java.io.ByteArrayInputStream. compressed))]
                   (slurp in :encoding "UTF-8"))
          declarations (:decls (parser/parse-ndjson-string ndjson))
          {:keys [env stats]} (strict-replay declarations)
          index (instance/build-instance-index env)]
      ;; Do not load bundled @[csimp], @[extern], or @[implemented_by]
      ;; attributes. The proof uses explicit lemmas, and the executable JVM
      ;; comparison should have no optional lowering seam.
      (reset! a/ansatz-env env)
      (reset! a/ansatz-instance-index index)
      {:env env
       :stats stats
       :resource-sha256 resource-sha
       :instance-count (count index)})))

(defn- seam-state
  ([] (seam-state (when @a/ansatz-env (a/env))))
  ([current-env]
   {:optimize-hook (if (nil? @a/optimize-hook) nil :installed)
    :codegen-registry (vec (sort (keys @a/codegen-registry)))
    :env-codegen-extensions
    (if current-env
      (sorted-map
       :csimp (count (env/get-extension current-env :csimp {}))
       :extern (count (env/get-extension current-env :extern #{}))
       :implemented-by
       (count (env/get-extension current-env :implemented-by {})))
      (sorted-map :csimp 0 :extern 0 :implemented-by 0))}))

(defn- seam-violations [state]
  (cond-> []
    (some? (:optimize-hook state))
    (conj {:reason :optimize-hook-installed})

    (seq (:codegen-registry state))
    (conj {:reason :codegen-registry-nonempty
           :entries (:codegen-registry state)})

    (some pos? (vals (:env-codegen-extensions state)))
    (conj {:reason :environment-codegen-extension-nonempty
           :extensions (:env-codegen-extensions state)})))

(defn- assert-seams-closed! []
  (let [state (seam-state)
        violations (seam-violations state)]
    (when (seq violations)
      (fail! "Ansatz runtime seams are not closed"
             {:violations violations}))
    state))

(defn- install-geometry-proof! []
  (binding [a/*verbose* false]
    (a/defn jolt-window-child-offset
      [offset :- Nat, start :- Nat]
      Nat
      (Nat.add offset start))
    (a/defn jolt-window-child-length
      [start :- Nat, end :- Nat]
      Nat
      (Nat.sub end start))
    (a/theorem jolt-window-slice-end-preserved
      [offset :- Nat,
       start :- Nat,
       end :- Nat,
       length-reconstructs-end
       :- (= Nat
             (Nat.add start (jolt-window-child-length start end))
             end)]
      (= Nat
         (Nat.add
          (jolt-window-child-offset offset start)
          (jolt-window-child-length start end))
         (Nat.add offset end))
      (simp jolt-window-child-offset)
      (apply Eq.trans)
      (exact
       (Nat.add_assoc
        offset start (jolt-window-child-length start end)))
      (change
       (= Nat
          (Nat.add
           offset
           (Nat.add start (jolt-window-child-length start end)))
          (Nat.add offset end)))
      (exact
       (congrArg
        (fn [value :- Nat] (Nat.add offset value))
        length-reconstructs-end)))
    (a/theorem jolt-window-slice-contained
      [capacity :- Nat,
       offset :- Nat,
       length :- Nat,
       start :- Nat,
       end :- Nat,
       tail :- Nat,
       room :- Nat,
       length-reconstructs-end
       :- (= Nat
             (Nat.add start (jolt-window-child-length start end))
             end),
       end-plus-tail :- (= Nat (Nat.add end tail) length),
       parent-plus-room
       :- (= Nat (Nat.add (Nat.add offset length) room) capacity)]
      ;; A constructive containment certificate: `tail + room` is the
      ;; non-negative remainder between the child end and backing capacity.
      (= Nat
         (Nat.add
          (Nat.add
           (jolt-window-child-offset offset start)
           (jolt-window-child-length start end))
          (Nat.add tail room))
         capacity)
      (rw
       [(jolt-window-slice-end-preserved
         offset start end length-reconstructs-end)
        (Nat.add_assoc offset end (Nat.add tail room))
        <-
        (Nat.add_assoc end tail room)
        end-plus-tail
        <-
        (Nat.add_assoc offset length room)
        parent-plus-room])))
  closure-roots)

(defn- push-expr! [^ArrayDeque pending value]
  (when (instance? Expr value)
    (.push pending value)))

(defn- expression-constants [root]
  (let [pending (ArrayDeque.)
        seen (IdentityHashMap.)
        constants (volatile! #{})]
    (push-expr! pending root)
    (while (not (.isEmpty pending))
      (let [^Expr current (.pop pending)]
        (when-not (.containsKey seen current)
          (.put seen current Boolean/TRUE)
          (case (expr/tag current)
            :const
            (vswap! constants conj (.toString (expr/const-name current)))

            :app
            (do (push-expr! pending (expr/app-fn current))
                (push-expr! pending (expr/app-arg current)))

            :lam
            (do (push-expr! pending (expr/lam-type current))
                (push-expr! pending (expr/lam-body current)))

            :forall
            (do (push-expr! pending (expr/forall-type current))
                (push-expr! pending (expr/forall-body current)))

            :let
            (do (push-expr! pending (expr/let-type current))
                (push-expr! pending (expr/let-value current))
                (push-expr! pending (expr/let-body current)))

            :mdata
            (push-expr! pending (expr/mdata-expr current))

            :proj
            (do
              (vswap! constants conj
                      (.toString (expr/proj-type-name current)))
              (push-expr! pending (expr/proj-struct current)))

            nil))))
    @constants))

(defn- names-from-array [values]
  (if values
    (into #{} (map #(.toString ^Object %)) values)
    #{}))

(defn- declaration-dependencies [^ConstantInfo declaration]
  (let [from-expressions
        (reduce into
                #{}
                (keep #(when % (expression-constants %))
                      [(.type declaration) (.value declaration)]))
        from-all (names-from-array (.all declaration))
        from-inductive
        (if (.isInduct declaration)
          (names-from-array (.ctors declaration))
          #{})
        from-ctor
        (if (and (.isCtor declaration) (.inductName declaration))
          #{(.toString (.inductName declaration))}
          #{})
        from-rules
        (if (.isRecursor declaration)
          (reduce
           (fn [names ^ConstantInfo$RecursorRule rule]
             (into (conj names (.toString (.ctor rule)))
                   (expression-constants (.rhs rule))))
           #{}
           (or (seq (.rules declaration)) []))
          #{})]
    (into #{} (concat from-expressions
                      from-all
                      from-inductive
                      from-ctor
                      from-rules))))

(defn- safety-label [^ConstantInfo declaration]
  (cond
    (.isDef declaration)
    (case (int (.safety declaration))
      0 :safe
      1 :unsafe
      2 :partial
      :unknown)

    (or (.isInduct declaration)
        (.isCtor declaration)
        (.isRecursor declaration)
        (.isOpaq declaration)
        (.isAxiom declaration))
    (if (.isUnsafe declaration) :unsafe :safe)

    :else :safe))

(defn- declaration-violations [^ConstantInfo declaration]
  (let [tag (env/ci-tag declaration)
        safety (safety-label declaration)]
    (cond-> []
      (= :axiom tag)
      ;; `a/foreign` is represented in the kernel as an axiom. The dependency
      ;; graph cannot distinguish those two trust holes, so both fail closed.
      (conj {:reason :axiom-or-foreign})

      (= :opaque tag)
      (conj {:reason :opaque})

      (= :quot tag)
      (conj {:reason :quot})

      (= :partial safety)
      (conj {:reason :partial})

      (= :unsafe safety)
      (conj {:reason :unsafe})

      (and (#{:def :thm} tag) (nil? (.value declaration)))
      (conj {:reason :missing-body}))))

(defn- proof-closure [current-env roots]
  (loop [pending (vec roots)
         seen #{}
         entries []
         violations []]
    (if-let [name-string (peek pending)]
      (if (contains? seen name-string)
        (recur (pop pending) seen entries violations)
        (if-let [^ConstantInfo declaration
                 (env/lookup current-env (kname/from-string name-string))]
          (let [entry (sorted-map
                       :name name-string
                       :safety (safety-label declaration)
                       :tag (env/ci-tag declaration))
                own-violations
                (mapv #(assoc % :name name-string
                              :tag (env/ci-tag declaration))
                      (declaration-violations declaration))
                dependencies
                (sort
                 (remove #(contains? seen %)
                         (declaration-dependencies declaration)))]
            (recur (into (pop pending) dependencies)
                   (conj seen name-string)
                   (conj entries entry)
                   (into violations own-violations)))
          (recur (pop pending)
                 (conj seen name-string)
                 entries
                 (conj violations
                       {:name name-string :reason :unresolved-constant}))))
      {:roots (vec roots)
       :constants (vec (sort-by :name entries))
       :violations (vec (sort-by (juxt :name :reason) violations))})))

(defn- root-declaration-digests [current-env roots]
  (into
   (sorted-map)
   (map
    (fn [name-string]
      (let [^ConstantInfo declaration
            (or (env/lookup current-env (kname/from-string name-string))
                (fail! "proof-root declaration is absent"
                       {:name name-string}))]
        [name-string
         (sorted-map
          :type-sha256 (full-expression-sha256 (.type declaration))
          :value-sha256 (full-expression-sha256 (.value declaration)))]))
    roots)))

(defn- shortest-dependency-path
  [current-env root target]
  (loop [pending (conj clojure.lang.PersistentQueue/EMPTY [root])
         discovered #{root}]
    (if-let [path (peek pending)]
      (let [current (peek path)]
        (if (= target current)
          path
          (let [declaration
                (env/lookup current-env (kname/from-string current))
                dependencies
                (if declaration
                  (sort
                   (remove discovered
                           (declaration-dependencies declaration)))
                  [])]
            (recur
             (into (pop pending)
                   (map #(conj path %) dependencies))
             (into discovered dependencies)))))
      nil)))

(defn- rejected-direct-inequality-audit [current-env]
  (let [closure (proof-closure current-env [rejected-inequality-root])
        path (shortest-dependency-path
              current-env rejected-inequality-root "propext")
        violations (:violations closure)]
    (require= expected-rejected-path path
              "direct inequality proof forbidden-dependency path")
    (require= [{:name "propext"
                :reason :axiom-or-foreign
                :tag :axiom}]
              violations
              "direct inequality proof forbidden dependencies")
    (sorted-map
     :blocked-conversion :start-le-end-to-length-reconstruction
     :closure-constant-count (count (:constants closure))
     :dependency-path path
     :forbidden violations
     :root rejected-inequality-root
     :status :rejected)))

(defn- assert-trust-controls! []
  (let [type0 (expr/sort' (level/succ level/zero))
        name-of #(kname/from-string %)
        controls
        {:axiom
         (env/mk-axiom (name-of "control-axiom") [] type0)
         :foreign
         ;; Ansatz's public `foreign` surface installs this exact kernel shape.
         (env/mk-axiom (name-of "control-foreign") [] type0)
         :opaque
         (env/mk-opaque (name-of "control-opaque") [] type0 type0)
         :quot
         (env/mk-quot (name-of "control-quot") [] type0 :quot)
         :partial
         (env/mk-def (name-of "control-partial") [] type0 type0
                     :safety :partial)
         :unsafe
         (env/mk-def (name-of "control-unsafe") [] type0 type0
                     :safety :unsafe)}
        expected
        {:axiom :axiom-or-foreign
         :foreign :axiom-or-foreign
         :opaque :opaque
         :quot :quot
         :partial :partial
         :unsafe :unsafe}]
    (doseq [[label declaration] controls]
      (let [reasons (set (map :reason
                              (declaration-violations declaration)))]
        (when-not (contains? reasons (expected label))
          (fail! "trust-boundary control was not rejected"
                 {:control label :reasons reasons}))))
    (when-not (= #{:optimize-hook-installed
                   :codegen-registry-nonempty
                   :environment-codegen-extension-nonempty}
                 (set
                  (map :reason
                       (seam-violations
                        {:optimize-hook :installed
                         :codegen-registry ["control"]
                         :env-codegen-extensions
                         {:csimp 1 :extern 0 :implemented-by 0}}))))
      (fail! "runtime-seam controls were not rejected"))
    {:constant-controls (vec (sort (keys controls)))
     :seam-controls [:codegen-registry
                     :environment-codegen-extension
                     :optimize-hook]}))

(defn- oracle-domain []
  (vec
   (for [capacity (range (inc capacity-max))
         offset (range (inc capacity))
         length (range (inc (- capacity offset)))
         start (range (inc length))
         end (range start (inc length))]
     [capacity offset length start end])))

(defn- oracle-rows []
  (mapv
   (fn [[capacity offset length start end]]
     [capacity
      offset
      length
      start
      end
      (+ offset start)
      (- end start)])
   (oracle-domain)))

(defn- render-corpus [rows]
  (str
   "{:schema :jolt.byte-window/slices-v1\n"
   " :columns [:capacity :offset :length :start :end"
   " :child-offset :child-length]\n"
   " :capacity-max " capacity-max "\n"
   " :parent-count " expected-parent-count "\n"
   " :slice-count " expected-slice-count "\n"
   " :rows [\n"
   (str/join "\n" (map #(str "  " (pr-str %)) rows))
   "\n ]}\n"))

(defn- render-closure [closure]
  (str
   "{:schema :jolt.byte-window/proof-closure-v1\n"
   " :roots " (pr-str (:roots closure)) "\n"
   " :count " (count (:constants closure)) "\n"
   " :constants [\n"
   (str/join "\n" (map #(str "  " (pr-str %))
                        (:constants closure)))
   "\n ]}\n"))

(def ^:private buggy-empty-tail-witness
  (sorted-map
   :capacity 1
   :correct-child [1 0]
   :end 1
   :length 1
   :offset 0
   :parent [0 1]
   :slice [1 1]
   :start 1
   :wrong-child [1 1]
   :wrong-child-end 2))

(def ^:private full-boundary-witness
  [16 0 16 0 16 0 16])

(defn- assert-controls! [rows]
  (let [{:keys [capacity offset length start end
                correct-child wrong-child wrong-child-end]}
        buggy-empty-tail-witness
        parent-end (+ offset length)
        [correct-offset correct-length] correct-child
        [wrong-offset wrong-length] wrong-child]
    (when-not (and (<= 0 offset)
                   (<= 0 length)
                   (<= (+ offset length) capacity)
                   (<= 0 start end length))
      (fail! "buggy witness does not satisfy the valid input domain"))
    (when-not (= [1 0]
                 [correct-offset correct-length])
      (fail! "correct empty-tail control changed"))
    (when-not (= wrong-child-end (+ wrong-offset wrong-length))
      (fail! "buggy witness endpoint is inconsistent"))
    (when-not (> wrong-child-end parent-end)
      (fail! "buggy child no longer escapes its parent"))
    (when-not (some #{[capacity offset length start end
                       correct-offset correct-length]}
                    rows)
      (fail! "buggy empty-tail control row is absent from the oracle"))
    (when-not (some #{full-boundary-witness} rows)
      (fail! "full-capacity non-vacuity witness is absent"))
    {:buggy-empty-tail buggy-empty-tail-witness
     :full-capacity full-boundary-witness}))

(defn- kernel-nat-call [reducer name-string arguments]
  (let [term (reduce expr/app
                     (expr/const' (kname/from-string name-string) [])
                     (map expr/lit-nat arguments))
        reduced (.whnf reducer term)]
    (when-not (expr/lit-nat? reduced)
      (fail! "kernel evaluation did not reduce to a Nat literal"
             {:function name-string
              :arguments arguments
              :result (expr/->string reduced)}))
    (long (expr/lit-nat-val reduced))))

(defn- validate-oracle! [rows]
  (let [expected-domain (oracle-domain)
        actual-domain (mapv #(subvec % 0 5) rows)]
    (require= expected-slice-count (count expected-domain)
              "enumerated domain slice count")
    (require= expected-slice-count (count rows) "oracle slice count")
    (require= expected-slice-count (count (set rows))
              "unique oracle row count")
    (require= expected-slice-count (count (set actual-domain))
              "unique oracle input count")
    (require= (set expected-domain) (set actual-domain)
              "complete oracle input domain")
    (require= expected-domain actual-domain
              "deterministic oracle input order"))
  (require=
   expected-parent-count
   (count (set (map #(subvec % 0 3) rows)))
   "oracle parent count")
  (let [current-ns (the-ns 'jolt.spike.ansatz-window-oracle)
        offset-var (ns-resolve current-ns 'jolt-window-child-offset)
        length-var (ns-resolve current-ns 'jolt-window-child-length)]
    (when-not (and offset-var length-var)
      (fail! "compiled Ansatz geometry functions are absent"))
    (let [offset-fn @offset-var
          length-fn @length-var
          checker (doto (TypeChecker. (a/env))
                    (.setFuel (int proof-fuel)))
          reducer (.getReducer checker)]
      (doseq [[capacity offset length start end
               child-offset child-length :as row] rows]
        (let [tail (- length end)
              room (- capacity (+ offset length))]
          (when-not (and (<= 0 offset)
                         (<= 0 length)
                         (<= (+ offset length) capacity)
                         (<= 0 start end length))
            (fail! "oracle contains an invalid input row" {:row row}))
          (require= (+ offset start) child-offset
                    "plain child-offset")
          (require= (- end start) child-length
                    "plain child-length")
          (require= end (+ start child-length)
                    "constructive length reconstruction")
          (require= length (+ end tail)
                    "constructive parent-tail reconstruction")
          (require= capacity (+ (+ offset length) room)
                    "constructive backing-room reconstruction")
          (require= capacity
                    (+ (+ child-offset child-length) (+ tail room))
                    "constructive containment certificate")
          (when-not (<= offset
                        child-offset
                        (+ child-offset child-length)
                        (+ offset length)
                        capacity)
            (fail! "oracle child escapes its parent or backing" {:row row}))
          (let [compiled-offset (offset-fn offset start)
                compiled-length (length-fn start end)]
            (when-not (and (integer? compiled-offset)
                           (not (neg? compiled-offset)))
              (fail! "compiled child-offset is not a Nat"
                     {:row row :actual compiled-offset}))
            (when-not (and (integer? compiled-length)
                           (not (neg? compiled-length)))
              (fail! "compiled child-length is not a Nat"
                     {:row row :actual compiled-length}))
            (require= child-offset compiled-offset
                      "compiled child-offset")
            (require= child-length compiled-length
                      "compiled child-length"))
          (require= child-offset
                    (kernel-nat-call reducer
                                     "jolt-window-child-offset"
                                     [offset start])
                    "kernel child-offset")
          (require= child-length
                    (kernel-nat-call reducer
                                     "jolt-window-child-length"
                                     [start end])
                    "kernel child-length")))))
  {:cases (count rows)
   :compiled-vs-kernel true
   :complete-domain true
   :constructive-certificates true
   :raw-compiled-nats true
   :plain-vs-kernel true})

(defn- canonical-manifest
  [{:keys [artifact init closure closure-sha corpus-sha
           controls differential rejected-direct-proof seams
           root-declarations trust-controls]}]
  (sorted-map
   :id :jolt.bytes/window-slice/v1
   :ansatz
   (sorted-map
    :coordinate (:coordinate artifact)
    :init-resource init-resource
    :init-resource-sha256 (:resource-sha256 init)
    :jar-sha256 (:jar-sha256 artifact)
    :source-commit (:source-commit artifact)
    :strict-replay
    (sorted-map
     :declaration-tags (get-in init [:stats :declaration-tags])
     :errors (get-in init [:stats :errors])
     :ok (get-in init [:stats :ok])
     :quot-validated (get-in init [:stats :quot-validated])
     :quot-validation (get-in init [:stats :quot-validation])
     :total (get-in init [:stats :total]))
    :version (:version artifact))
   :claims
   [:bundled-environment-strictly-replayed
    :geometry-definitions-kernel-checked
    :constructive-geometry-theorems-kernel-checked
    :proof-closure-excludes-forbidden-declarations
    :bounded-oracle-exhaustive-through-capacity-16
    :bounded-oracle-satisfies-constructive-hypotheses
    :compiled-jvm-and-kernel-agree-on-bounded-oracle]
   :controls controls
   :mapping
   (sorted-map
    :hypotheses
    (sorted-map
     :capacity :generated-backing-size
     :end-plus-tail :derived-parent-tail
     :length-reconstructs-end :derived-child-span
     :parent-contained :dependent-offset-length
     :parent-plus-room :derived-backing-room
     :slice-valid :dependent-start-end)
    :conclusions
    (sorted-map
     :child-length :runtime-count
     :child-offset :runtime-contents
     :containment-certificate :runtime-count-and-contents))
   :oracle
   (sorted-map
    :capacity-max capacity-max
    :columns [:capacity :offset :length :start :end
              :child-offset :child-length]
    :parent-count expected-parent-count
    :resource "resources/byte-window-slices-v1.edn"
    :sha256 corpus-sha
    :slice-count expected-slice-count)
   :proof
   (sorted-map
    :definitions definition-names
    :constructive-hypotheses
    [:length-reconstructs-end
     :end-plus-tail
     :parent-plus-room]
    :dependency-closure
    (sorted-map
     :constant-count (count (:constants closure))
     :forbidden
     [:axiom :foreign :missing-body :opaque :partial :quot :unsafe
      :unresolved-constant]
     :resource "resources/proof-closure-v1.edn"
     :sha256 closure-sha)
    :rejected-direct-inequality-proof rejected-direct-proof
    :root-declarations
    (sorted-map
     :encoding-format
     :jolt.ansatz/canonical-proof-root-expression-v1
     :encoding-controls
     (assert-expression-encoding-controls!)
     :sha256 root-declarations)
    :runtime-seams seams
    :theorems theorem-names
    :trust-controls trust-controls)
   :runtime
   (sorted-map
    :hegel-property :pending
    :pending-file "pending/jolt/bytes_property_test.clj"
    :property-var
    'jolt.bytes-property-test/valid-window-slices-follow-proved-geometry
    :shrink-control-var
    'jolt.bytes-property-test/pending-shrink-valid-control!
    :window-implemented? false)
   :runtime-only
   [:signed-traversal
    :backing-alias
    :invalid-rejection
    :machine-integer-overflow
    :nested-slices]
   :schema :jolt.byte-window-oracle/provenance-v1
   :status :verified-constructive-model-and-bounded-oracle
   :toolchain
   (sorted-map
    :clojure-version clojure-runtime-version)
   :validation differential
   :not-claimed
   [:ansatz-codegen-soundness
    :direct-unbounded-inequality-theorem
    :inequality-to-constructive-witness-conversion
    :jolt-window-implementation-correctness
    :machine-integer-overflow-safety
    :mutable-backing-or-alias-safety
    :native-lifecycle-or-concurrency-safety
    :portable-executable-extraction]))

(defn- render-manifest [manifest]
  (str (pr-str manifest) "\n"))

(defn- build-artifacts []
  (let [_ (require= clojure-runtime-version
                    (clojure-version)
                    "Clojure runtime version")
        artifact (verify-ansatz-artifact!)
        initial-seams (assert-seams-closed!)
        init (load-strict-init!)
        _ (assert-seams-closed!)
        _ (install-geometry-proof!)
        seams (assert-seams-closed!)
        trust-controls (assert-trust-controls!)
        rejected-direct-proof
        (rejected-direct-inequality-audit (a/env))
        closure (proof-closure (a/env) closure-roots)
        _ (when (seq (:violations closure))
            (fail! "proof dependency closure crossed a forbidden boundary"
                   {:violations (:violations closure)}))
        root-declarations
        (root-declaration-digests (a/env) closure-roots)
        closure-text (render-closure closure)
        closure-sha (sha256-text closure-text)
        rows (oracle-rows)
        controls (assert-controls! rows)
        differential (validate-oracle! rows)
        corpus-text (render-corpus rows)
        corpus-sha (sha256-text corpus-text)
        manifest
        (canonical-manifest
         {:artifact artifact
          :init init
          :closure closure
          :closure-sha closure-sha
          :corpus-sha corpus-sha
          :controls controls
          :differential differential
          :rejected-direct-proof rejected-direct-proof
          :root-declarations root-declarations
          :seams seams
          :trust-controls trust-controls})
        manifest-text (render-manifest manifest)]
    ;; The initial and final seam checks should be identical. Arity metadata is
    ;; allowed to grow; optimizer/codegen seams are not.
    (require= initial-seams seams "Ansatz closed runtime seams")
    {:closure closure
     :closure-text closure-text
     :corpus-text corpus-text
     :manifest manifest
     :manifest-text manifest-text}))

(defn- write-atomically! [file text]
  (let [parent (or (.getParentFile file) (io/file "."))
        _ (.mkdirs parent)
        temporary (io/file parent (str "." (.getName file) ".tmp"))]
    (spit temporary text :encoding "UTF-8")
    (Files/move
     (.toPath temporary)
     (.toPath file)
     (into-array
      CopyOption
      [StandardCopyOption/REPLACE_EXISTING])))
  file)

(defn- assert-file-text! [file expected]
  (when-not (.isFile file)
    (fail! "generated artifact is absent" {:file (.getPath file)}))
  (let [actual (slurp file :encoding "UTF-8")]
    (when-not (= expected actual)
      (fail! "generated artifact is stale"
             {:file (.getPath file)
              :expected-sha256 (sha256-text expected)
              :actual-sha256 (sha256-text actual)}))))

(defn- structural-artifact-checks! []
  (let [corpus (edn/read-string (slurp corpus-file :encoding "UTF-8"))
        closure (edn/read-string (slurp closure-file :encoding "UTF-8"))
        manifest (edn/read-string (slurp manifest-file :encoding "UTF-8"))]
    (require= expected-parent-count (:parent-count corpus)
              "committed corpus parent count")
    (require= expected-slice-count (:slice-count corpus)
              "committed corpus slice count")
    (require= expected-slice-count (count (:rows corpus))
              "committed corpus row count")
    (require= (count (:constants closure)) (:count closure)
              "committed closure count")
    (require= :verified-constructive-model-and-bounded-oracle
              (:status manifest)
              "manifest status")
    (require= :jolt.bytes/window-slice/v1
              (:id manifest)
              "manifest id")
    (require= clojure-runtime-version
              (clojure-version)
              "Clojure runtime version")
    (require= clojure-runtime-version
              (get-in manifest [:toolchain :clojure-version])
              "manifest Clojure runtime version")
    (require= (set closure-roots)
              (set (keys (get-in manifest
                                 [:proof :root-declarations :sha256])))
              "manifest proof-root declarations")
    (require=
     'jolt.bytes-property-test/valid-window-slices-follow-proved-geometry
     (get-in manifest [:runtime :property-var])
     "manifest runtime property var")
    (when-not (seq (:runtime-only manifest))
      (fail! "manifest has no runtime-only obligations"))
    (when-not (and (map? (get-in manifest [:mapping :hypotheses]))
                   (map? (get-in manifest [:mapping :conclusions])))
      (fail! "manifest has no proof-to-runtime mapping"))
    (when (true? (get-in manifest [:runtime :window-implemented?]))
      (fail! "manifest falsely claims a Window implementation"))
    true))

(defn generate! []
  (let [{:keys [closure-text corpus-text manifest-text manifest]}
        (build-artifacts)]
    (write-atomically! corpus-file corpus-text)
    (write-atomically! closure-file closure-text)
    (write-atomically! manifest-file manifest-text)
    (structural-artifact-checks!)
    (println
     (pr-str
      {:status :generated
       :parents expected-parent-count
       :slices expected-slice-count
       :proof-closure
       (get-in manifest [:proof :dependency-closure :constant-count])
       :corpus-sha256 (get-in manifest [:oracle :sha256])}))
    manifest))

(defn verify! []
  (let [{:keys [closure-text corpus-text manifest-text manifest]}
        (build-artifacts)]
    (assert-file-text! corpus-file corpus-text)
    (assert-file-text! closure-file closure-text)
    (assert-file-text! manifest-file manifest-text)
    (structural-artifact-checks!)
    (println
     (pr-str
      {:status :verified
       :parents expected-parent-count
       :slices expected-slice-count
       :proof-closure
       (get-in manifest [:proof :dependency-closure :constant-count])
       :corpus-sha256 (get-in manifest [:oracle :sha256])}))
    manifest))

(defn -main [& [command]]
  (case command
    "generate" (generate!)
    "verify" (verify!)
    (fail! "usage: clojure -M:generate | clojure -M:verify"
           {:command command})))
