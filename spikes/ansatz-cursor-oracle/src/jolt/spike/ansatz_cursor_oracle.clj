(ns jolt.spike.ansatz-cursor-oracle
  "Strict, reproducible Ansatz proof/oracle spike for immutable read cursors.

  This is JVM development tooling. It proves a pure natural-number transition
  model and emits portable EDN. It is neither a compiler nor a proof about a
  future machine-integer or mutable runtime implementation."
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
            [clojure.string :as str]
            [jolt.bytes.cursor-oracle :as reference])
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
(def ^:private limit-max 16)
(def ^:private size-max 16)
(def ^:private expected-read-count 2601)
(def ^:private expected-composition-count 4845)

(def ^:private definition-names
  ["jolt-cursor-next"
   "jolt-cursor-remaining"
   "jolt-cursor-can-read"
   "jolt-cursor-commit"])

(def ^:private theorem-names
  ["jolt-cursor-advance-composes"
   "jolt-cursor-advance-contained"
   "jolt-cursor-commit-success"
   "jolt-cursor-commit-failure"
   "jolt-cursor-advance-zero"])

(def ^:private closure-roots
  (vec (concat definition-names theorem-names)))

(def ^:private rejected-remaining-root
  "jolt-cursor-remaining-exact")

(def ^:private corpus-file
  (io/file "resources" "byte-cursor-reads-v1.edn"))
(def ^:private closure-file
  (io/file "resources" "cursor-proof-closure-v1.edn"))
(def ^:private manifest-file
  (io/file "provenance.edn"))
(def ^:private portable-reference-file
  (io/file "portable-src" "jolt" "bytes" "cursor_oracle.cljc"))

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

(defn- install-cursor-proof! []
  (binding [a/*verbose* false]
    (a/defn jolt-cursor-next
      [position :- Nat, size :- Nat]
      Nat
      (Nat.add position size))
    (a/defn jolt-cursor-remaining
      [position :- Nat, limit :- Nat]
      Nat
      (Nat.sub limit position))
    (a/defn jolt-cursor-can-read
      [position :- Nat, limit :- Nat, size :- Nat]
      Bool
      (Nat.ble (Nat.add position size) limit))
    (a/defn jolt-cursor-commit
      [accepted :- Bool, position :- Nat, size :- Nat]
      Nat
      (if accepted
        (Nat.add position size)
        position))
    (a/theorem jolt-cursor-advance-composes
      [position :- Nat, first-size :- Nat, second-size :- Nat]
      (= Nat
         (jolt-cursor-next
          (jolt-cursor-next position first-size)
          second-size)
         (jolt-cursor-next
          position
          (Nat.add first-size second-size)))
      (change
       (= Nat
          (Nat.add (Nat.add position first-size) second-size)
          (Nat.add position (Nat.add first-size second-size))))
      (exact (Nat.add_assoc position first-size second-size)))
    (a/theorem jolt-cursor-advance-contained
      [position :- Nat,
       size :- Nat,
       tail :- Nat,
       limit :- Nat,
       within-limit
       :- (= Nat (Nat.add (Nat.add position size) tail) limit)]
      (= Nat
         (Nat.add (jolt-cursor-next position size) tail)
         limit)
      (change
       (= Nat (Nat.add (Nat.add position size) tail) limit))
      (exact within-limit))
    (a/theorem jolt-cursor-commit-success
      [position :- Nat, size :- Nat]
      (= Nat
         (jolt-cursor-commit true position size)
         (jolt-cursor-next position size))
      (rfl))
    (a/theorem jolt-cursor-commit-failure
      [position :- Nat, size :- Nat]
      (= Nat (jolt-cursor-commit false position size) position)
      (rfl))
    (a/theorem jolt-cursor-advance-zero
      [position :- Nat]
      (= Nat (jolt-cursor-next position 0) position)
      (change (= Nat (Nat.add position 0) position))
      (exact (Nat.add_zero position)))
    (a/theorem jolt-cursor-remaining-exact
      [position :- Nat,
       size :- Nat,
       tail :- Nat,
       limit :- Nat,
       within-limit
       :- (= Nat (Nat.add (Nat.add position size) tail) limit)]
      (= Nat
         (jolt-cursor-remaining
          (jolt-cursor-next position size)
          limit)
         tail)
      (change
       (= Nat (Nat.sub limit (Nat.add position size)) tail))
      (rw [<- within-limit])
      (exact
       (Nat.add_sub_cancel_left (Nat.add position size) tail))))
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

(defn- rejected-remaining-audit [current-env]
  (let [closure (proof-closure current-env [rejected-remaining-root])
        path
        (shortest-dependency-path
         current-env rejected-remaining-root "propext")
        violations (:violations closure)]
    (require= [{:name "propext"
                :reason :axiom-or-foreign
                :tag :axiom}]
              violations
              "exact remaining theorem forbidden dependencies")
    (when-not (= [rejected-remaining-root
                  "Nat.add_sub_cancel_left"]
                 (subvec path 0 2))
      (fail! "exact remaining theorem dependency path changed"
             {:path path}))
    (when-not (= "propext" (peek path))
      (fail! "exact remaining theorem no longer reaches propext"
             {:path path}))
    (sorted-map
     :bounded-replacement
     :exhaustive-remaining-check-through-limit-and-size-16
     :closure-constant-count (count (:constants closure))
     :dependency-path path
     :forbidden violations
     :root rejected-remaining-root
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

(defn- read-domain []
  (vec
   (for [limit (range (inc limit-max))
         position (range (inc limit))
         size (range (inc size-max))]
     [limit position size])))

(defn- read-rows []
  (mapv
   (fn [[limit position size]]
     (let [remaining (- limit position)
           accepted? (<= size remaining)
           next-position (+ position size)
           committed-position (if accepted? next-position position)
           remaining-after
           (if accepted? (- remaining size) remaining)]
       [limit
        position
        size
        accepted?
        next-position
        committed-position
        remaining
        remaining-after
        (when accepted? position)
        (when accepted? next-position)]))
   (read-domain)))

(defn- composition-domain []
  (vec
   (for [limit (range (inc limit-max))
         position (range (inc limit))
         first-size (range (inc (- limit position)))
         second-size
         (range (inc (- limit position first-size)))]
     [limit position first-size second-size])))

(defn- composition-rows []
  (mapv
   (fn [[limit position first-size second-size]]
     (let [after-first (+ position first-size)
           after-second (+ after-first second-size)]
       [limit
        position
        first-size
        second-size
        after-first
        after-second
        (- limit after-second)]))
   (composition-domain)))

(defn- render-corpus [reads compositions]
  (str
   "{:schema :jolt.byte-cursor/reads-v1\n"
   " :limit-max " limit-max "\n"
   " :size-max " size-max "\n"
   " :read-columns [:limit :position :size :accepted?"
   " :next-position :committed-position :remaining-before"
   " :remaining-after :read-start :read-end]\n"
   " :read-count " expected-read-count "\n"
   " :read-rows [\n"
   (str/join "\n" (map #(str "  " (pr-str %)) reads))
   "\n ]\n"
   " :composition-columns [:limit :position :first-size :second-size"
   " :after-first :after-second :remaining-after]\n"
   " :composition-count " expected-composition-count "\n"
   " :composition-rows [\n"
   (str/join "\n" (map #(str "  " (pr-str %)) compositions))
   "\n ]}\n"))

(defn- render-closure [closure]
  (str
   "{:schema :jolt.byte-cursor/proof-closure-v1\n"
   " :roots " (pr-str (:roots closure)) "\n"
   " :count " (count (:constants closure)) "\n"
   " :constants [\n"
   (str/join "\n" (map #(str "  " (pr-str %))
                        (:constants closure)))
   "\n ]}\n"))

(defn- row->reference
  [[limit position size]]
  (let [{:keys [accepted? position remaining span]}
        (reference/read-step limit position size)]
    [accepted?
     position
     remaining
     (first span)
     (second span)]))

(defn- corrected-violation
  [[limit position size _ next-position committed-position
    _ remaining-after read-start read-end :as row]]
  (let [[expected-accepted?
         expected-position
         expected-remaining
         expected-start
         expected-end]
        (row->reference row)]
    (when-not
     (= [expected-accepted?
         next-position
         expected-position
         expected-remaining
         expected-start
         expected-end]
        [(<= (+ position size) limit)
         (+ position size)
         committed-position
         remaining-after
         read-start
         read-end])
      row)))

(defn- buggy-failure-consumes-violation
  [[limit position size accepted? next-position :as row]]
  (when (and (not accepted?)
             (not= position next-position))
    row))

(defn- buggy-exclusive-boundary-violation
  [[limit position size accepted? :as row]]
  (let [buggy-accepted? (< (+ position size) limit)]
    (when (not= accepted? buggy-accepted?)
      row)))

(defn- assert-controls! [reads]
  (let [corrected-witness (some corrected-violation reads)
        failure-witness
        (some buggy-failure-consumes-violation reads)
        exclusive-witness
        (some buggy-exclusive-boundary-violation reads)
        zero-success
        (some #(when (= [0 0 0 true] (subvec % 0 4)) %) reads)
        exact-tail
        (some #(when (= [16 0 16 true] (subvec % 0 4)) %) reads)
        rejected
        (some #(when (= [0 0 1 false] (subvec % 0 4)) %) reads)]
    (when corrected-witness
      (fail! "corrected semantic violation query was SAT"
             {:witness corrected-witness}))
    (when-not failure-witness
      (fail! "failure-consumes buggy control was unexpectedly UNSAT"))
    (when-not exclusive-witness
      (fail! "exclusive-boundary buggy control was unexpectedly UNSAT"))
    (when-not (and zero-success exact-tail rejected)
      (fail! "cursor boundary domain is vacuous"
             {:zero-success zero-success
              :exact-tail exact-tail
              :rejected rejected}))
    (sorted-map
     :buggy-exclusive-boundary
     (sorted-map :result :sat :witness exclusive-witness)
     :buggy-failure-consumes
     (sorted-map :result :sat :witness failure-witness)
     :corrected-violation-query
     (sorted-map :domain-count (count reads) :result :unsat)
     :nonvacuity
     (sorted-map
      :exact-tail-success exact-tail
      :insufficient-input rejected
      :zero-read-success zero-success))))

(defn- kernel-call [reducer name-string arguments]
  (let [term (reduce expr/app
                     (expr/const' (kname/from-string name-string) [])
                     arguments)]
    (.whnf reducer term)))

(defn- kernel-nat-call [reducer name-string arguments]
  (let [reduced
        (kernel-call reducer
                     name-string
                     (map expr/lit-nat arguments))]
    (when-not (expr/lit-nat? reduced)
      (fail! "kernel evaluation did not reduce to a Nat literal"
             {:function name-string
              :arguments arguments
              :result (expr/->string reduced)}))
    (long (expr/lit-nat-val reduced))))

(defn- kernel-bool-call [reducer name-string arguments]
  (let [reduced
        (kernel-call reducer
                     name-string
                     (map expr/lit-nat arguments))]
    (when-not (expr/const? reduced)
      (fail! "kernel evaluation did not reduce to a Bool constructor"
             {:function name-string
              :arguments arguments
              :result (expr/->string reduced)}))
    (case (.toString (expr/const-name reduced))
      "Bool.true" true
      "Bool.false" false
      (fail! "kernel evaluation reduced to an unknown Bool constructor"
             {:function name-string
              :arguments arguments
              :result (expr/->string reduced)}))))

(defn- kernel-commit-call
  [reducer accepted? position size]
  (let [accepted-expression
        (expr/const'
         (kname/from-string (if accepted? "Bool.true" "Bool.false"))
         [])
        reduced
        (kernel-call reducer
                     "jolt-cursor-commit"
                     [accepted-expression
                      (expr/lit-nat position)
                      (expr/lit-nat size)])]
    (when-not (expr/lit-nat? reduced)
      (fail! "kernel cursor commit did not reduce to a Nat literal"
             {:accepted? accepted?
              :position position
              :size size
              :result (expr/->string reduced)}))
    (long (expr/lit-nat-val reduced))))

(defn- validate-oracle! [reads compositions]
  (let [expected-domain (read-domain)
        actual-domain (mapv #(subvec % 0 3) reads)]
    (require= expected-read-count (count expected-domain)
              "enumerated read domain count")
    (require= expected-read-count (count reads) "oracle read count")
    (require= expected-read-count (count (set reads))
              "unique oracle read row count")
    (require= expected-read-count (count (set actual-domain))
              "unique oracle read input count")
    (require= (set expected-domain) (set actual-domain)
              "complete read input domain")
    (require= expected-domain actual-domain
              "deterministic read input order"))
  (let [expected-domain (composition-domain)
        actual-domain (mapv #(subvec % 0 4) compositions)]
    (require= expected-composition-count (count expected-domain)
              "enumerated composition domain count")
    (require= expected-composition-count (count compositions)
              "oracle composition count")
    (require= expected-composition-count (count (set compositions))
              "unique oracle composition row count")
    (require= expected-composition-count (count (set actual-domain))
              "unique oracle composition input count")
    (require= expected-domain actual-domain
              "deterministic composition input order"))
  (let [current-ns (the-ns 'jolt.spike.ansatz-cursor-oracle)
        next-var (ns-resolve current-ns 'jolt-cursor-next)
        remaining-var (ns-resolve current-ns 'jolt-cursor-remaining)
        can-read-var (ns-resolve current-ns 'jolt-cursor-can-read)
        commit-var (ns-resolve current-ns 'jolt-cursor-commit)]
    (when-not (and next-var remaining-var can-read-var commit-var)
      (fail! "compiled Ansatz cursor functions are absent"))
    (let [next-fn @next-var
          remaining-fn @remaining-var
          can-read-fn @can-read-var
          commit-fn @commit-var
          checker (doto (TypeChecker. (a/env))
                    (.setFuel (int proof-fuel)))
          reducer (.getReducer checker)]
      (doseq [[limit position size accepted?
               next-position committed-position remaining-before
               remaining-after read-start read-end :as row] reads]
        (when-not (and (<= 0 limit limit-max)
                       (<= 0 position limit)
                       (<= 0 size size-max))
          (fail! "oracle contains an invalid natural-number input"
                 {:row row}))
        (let [plain-remaining (- limit position)
              plain-accepted? (<= size plain-remaining)
              plain-next (+ position size)
              plain-committed (if plain-accepted?
                                plain-next
                                position)
              plain-after (if plain-accepted?
                            (- plain-remaining size)
                            plain-remaining)]
          (require= plain-remaining remaining-before
                    "plain remaining before")
          (require= plain-accepted? accepted?
                    "plain strict acceptance")
          (require= plain-next next-position
                    "plain exact next position")
          (require= plain-committed committed-position
                    "plain committed position")
          (require= plain-after remaining-after
                    "plain remaining after")
          (require= (when accepted? position) read-start
                    "plain read start")
          (require= (when accepted? next-position) read-end
                    "plain read end")
          (when accepted?
            (when-not (<= position next-position limit)
              (fail! "accepted cursor read escapes its limit" {:row row}))
            (require= size (- read-end read-start)
                      "accepted read span length")
            (require= limit (+ next-position remaining-after)
                      "accepted constructive remainder")
            (when (zero? size)
              (require= position committed-position
                        "zero read identity"))
            (when (= size remaining-before)
              (require= limit committed-position
                        "exact-tail commit")
              (require= 0 remaining-after
                        "exact-tail remaining")))
          (when-not accepted?
            (require= position committed-position
                      "failure no consumption")
            (require= remaining-before remaining-after
                      "failure preserves remaining")
            (when (or (some? read-start) (some? read-end))
              (fail! "rejected cursor read exposed a partial span"
                     {:row row})))
          (require= next-position
                    (next-fn position size)
                    "compiled next position")
          (require= remaining-before
                    (remaining-fn position limit)
                    "compiled remaining before")
          (require= accepted?
                    (can-read-fn position limit size)
                    "compiled strict acceptance")
          (require= committed-position
                    (commit-fn accepted? position size)
                    "compiled commit")
          (require= next-position
                    (kernel-nat-call reducer
                                     "jolt-cursor-next"
                                     [position size])
                    "kernel next position")
          (require= remaining-before
                    (kernel-nat-call reducer
                                     "jolt-cursor-remaining"
                                     [position limit])
                    "kernel remaining before")
          (require= accepted?
                    (kernel-bool-call reducer
                                      "jolt-cursor-can-read"
                                      [position limit size])
                    "kernel strict acceptance")
          (require= committed-position
                    (kernel-commit-call
                     reducer accepted? position size)
                    "kernel commit")
          (let [{reference-accepted? :accepted?
                 reference-position :position
                 reference-remaining :remaining
                 reference-span :span}
                (reference/read-step limit position size)]
            (require= accepted? reference-accepted?
                      "portable reference acceptance")
            (require= committed-position reference-position
                      "portable reference position")
            (require= remaining-after reference-remaining
                      "portable reference remaining")
            (require= [read-start read-end]
                      (if reference-span
                        reference-span
                        [nil nil])
                      "portable reference span"))))
      (doseq [[limit position first-size second-size
               after-first after-second remaining-after :as row]
              compositions]
        (let [combined-size (+ first-size second-size)
              first-result
              (reference/read-step limit position first-size)
              second-result
              (reference/read-step
               limit (:position first-result) second-size)
              combined-result
              (reference/read-step limit position combined-size)]
          (when-not (and (:accepted? first-result)
                         (:accepted? second-result)
                         (:accepted? combined-result))
            (fail! "composition oracle contains a rejected step"
                   {:row row
                    :first first-result
                    :second second-result
                    :combined combined-result}))
          (require= (+ position first-size) after-first
                    "composition after first")
          (require= (+ after-first second-size) after-second
                    "composition after second")
          (require= (:position second-result)
                    (:position combined-result)
                    "portable composition final position")
          (require= after-second (:position combined-result)
                    "composition oracle final position")
          (require= remaining-after (:remaining combined-result)
                    "composition remaining")
          (require= [position after-first]
                    (:span first-result)
                    "split first span")
          (require= [after-first after-second]
                    (:span second-result)
                    "split second span")
          (require= [position after-second]
                    (:span combined-result)
                    "combined span")
          (require= after-second
                    (next-fn (next-fn position first-size)
                             second-size)
                    "compiled sequential composition")
          (require= after-second
                    (next-fn position combined-size)
                    "compiled combined composition")
          (require= after-second
                    (kernel-nat-call reducer
                                     "jolt-cursor-next"
                                     [(kernel-nat-call
                                       reducer
                                       "jolt-cursor-next"
                                       [position first-size])
                                      second-size])
                    "kernel sequential composition")
          (require= after-second
                    (kernel-nat-call reducer
                                     "jolt-cursor-next"
                                     [position combined-size])
                    "kernel combined composition")))))
  {:composition-cases (count compositions)
   :compiled-vs-kernel true
   :complete-composition-domain true
   :complete-read-domain true
   :constructive-certificates true
   :failure-atomicity true
   :portable-reference true
   :raw-compiled-nats-and-bools true
   :read-cases (count reads)
   :split-laws true})

(defn- canonical-manifest
  [{:keys [artifact init closure closure-sha corpus-sha
           controls differential portable-reference-sha seams
           rejected-remaining root-declarations trust-controls]}]
  (sorted-map
   :id :jolt.bytes/cursor-read/v1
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
    :cursor-definitions-kernel-checked
    :constructive-cursor-theorems-kernel-checked
    :proof-closure-excludes-forbidden-declarations
    :bounded-read-oracle-exhaustive-through-limit-and-size-16
    :strict-inclusive-acceptance
    :exact-successful-advancement
    :failure-consumes-nothing
    :zero-read-is-identity
    :bounded-exact-tail-read-reaches-limit
    :bounded-composition-and-split-laws
    :compiled-jvm-kernel-and-portable-reference-agree]
   :controls controls
   :mapping
   (sorted-map
    :hypotheses
    (sorted-map
     :accepted
     :derived-position-plus-size-less-than-or-equal-to-limit
     :cursor-valid :dependent-position-within-limit
     :natural-domain :generated-limit-position-and-size
     :within-limit :derived-next-position-plus-tail-equals-limit)
    :conclusions
    (sorted-map
     :commit :runtime-returned-cursor
     :composition :runtime-sequential-read-equivalence
     :containment :runtime-position-bounds
     :failure-atomicity :runtime-original-cursor-unchanged
     :remaining :runtime-count
     :split :runtime-read-window-boundaries))
   :oracle
   (sorted-map
    :composition-columns
    [:limit :position :first-size :second-size
     :after-first :after-second :remaining-after]
    :composition-count expected-composition-count
    :limit-max limit-max
    :read-columns
    [:limit :position :size :accepted? :next-position
     :committed-position :remaining-before :remaining-after
     :read-start :read-end]
    :read-count expected-read-count
    :resource "resources/byte-cursor-reads-v1.edn"
    :sha256 corpus-sha
    :size-max size-max)
   :portable-reference
   (sorted-map
    :file "portable-src/jolt/bytes/cursor_oracle.cljc"
    :hegel-gate
    "runtime-gate/src/jolt/spike/cursor_oracle_hegel_gate.clj"
    :hegel-git-sha
    "e03127174bcaea4ffa1c0cef11bde0efa009e9dc"
    :independent-of-ansatz-codegen true
    :jolt-runtime-gate "runtime-gate/src/jolt/spike/cursor_oracle_gate.clj"
    :sha256 portable-reference-sha)
   :proof
   (sorted-map
    :definitions definition-names
    :constructive-hypotheses [:within-limit]
    :dependency-closure
    (sorted-map
     :constant-count (count (:constants closure))
     :forbidden
     [:axiom :foreign :missing-body :opaque :partial :quot :unsafe
      :unresolved-constant]
     :resource "resources/cursor-proof-closure-v1.edn"
     :sha256 closure-sha)
    :rejected-exact-remaining-theorem rejected-remaining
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
    :cursor-implemented? false
    :hegel-property :pending
    :pending-file "pending/jolt/cursor_property_test.clj"
    :property-var
    'jolt.cursor-property-test/cursor-reads-follow-proved-transition
    :shrink-control-var
    'jolt.cursor-property-test/pending-shrink-failure-atomicity-control!)
   :runtime-only
   [:negative-size-rejection
    :position-greater-than-limit-rejection
    :machine-integer-overflow
    :mutable-backing-and-alias-observation
    :native-memory-lifetime
    :concurrent-cursor-use
    :allocation-and-throughput]
   :schema :jolt.byte-cursor-oracle/provenance-v1
   :status :verified-constructive-cursor-model-and-bounded-oracle
   :toolchain
   (sorted-map
    :clojure-version clojure-runtime-version)
   :validation differential
   :not-claimed
   [:ansatz-codegen-soundness
    :cursor-runtime-implementation-correctness
    :jolt-window-and-cursor-composition-correctness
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
        _ (install-cursor-proof!)
        seams (assert-seams-closed!)
        trust-controls (assert-trust-controls!)
        rejected-remaining (rejected-remaining-audit (a/env))
        closure (proof-closure (a/env) closure-roots)
        _ (when (seq (:violations closure))
            (fail! "proof dependency closure crossed a forbidden boundary"
                   {:violations (:violations closure)}))
        root-declarations
        (root-declaration-digests (a/env) closure-roots)
        closure-text (render-closure closure)
        closure-sha (sha256-text closure-text)
        reads (read-rows)
        compositions (composition-rows)
        controls (assert-controls! reads)
        differential (validate-oracle! reads compositions)
        corpus-text (render-corpus reads compositions)
        corpus-sha (sha256-text corpus-text)
        portable-reference-sha
        (sha256-bytes (Files/readAllBytes
                       (.toPath portable-reference-file)))
        manifest
        (canonical-manifest
         {:artifact artifact
          :init init
          :closure closure
          :closure-sha closure-sha
          :corpus-sha corpus-sha
          :controls controls
          :differential differential
          :portable-reference-sha portable-reference-sha
          :rejected-remaining rejected-remaining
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
    (require= expected-read-count (:read-count corpus)
              "committed corpus read count")
    (require= expected-read-count (count (:read-rows corpus))
              "committed corpus read row count")
    (require= expected-composition-count (:composition-count corpus)
              "committed corpus composition count")
    (require= expected-composition-count
              (count (:composition-rows corpus))
              "committed corpus composition row count")
    (require= (count (:constants closure)) (:count closure)
              "committed closure count")
    (require= :verified-constructive-cursor-model-and-bounded-oracle
              (:status manifest)
              "manifest status")
    (require= :jolt.bytes/cursor-read/v1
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
     'jolt.cursor-property-test/cursor-reads-follow-proved-transition
     (get-in manifest [:runtime :property-var])
     "manifest runtime property var")
    (when-not (seq (:runtime-only manifest))
      (fail! "manifest has no runtime-only obligations"))
    (when-not (and (map? (get-in manifest [:mapping :hypotheses]))
                   (map? (get-in manifest [:mapping :conclusions])))
      (fail! "manifest has no proof-to-runtime mapping"))
    (when (true? (get-in manifest [:runtime :cursor-implemented?]))
      (fail! "manifest falsely claims a Cursor implementation"))
    (require=
     (sha256-bytes (Files/readAllBytes (.toPath portable-reference-file)))
     (get-in manifest [:portable-reference :sha256])
     "portable reference SHA-256")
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
       :reads expected-read-count
       :compositions expected-composition-count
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
       :reads expected-read-count
       :compositions expected-composition-count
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
