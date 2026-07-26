(ns jolt.bytes.test-runner
  (:require [clojure.edn :as edn]
            [jolt.bytes :as bytes]))

(def ^:private assertion-count (atom 0))

(defn- fail!
  [message data]
  (throw (ex-info message data)))

(defn- check!
  ([condition message]
   (check! condition message {}))
  ([condition message data]
   (swap! assertion-count inc)
   (when-not condition
     (fail! message data))))

(defn- check=
  [expected actual message]
  (check! (= expected actual)
          message
          {:expected expected :actual actual}))

(defn- error-reason
  [f]
  (try
    (f)
    :did-not-throw
    (catch Throwable error
      (:jolt.bytes/error (ex-data error)))))

(defn- index-error?
  [f]
  (try
    (f)
    false
    (catch IndexOutOfBoundsException _
      true)))

(defn- throws? [f]
  (try
    (f)
    false
    (catch Throwable _
      true)))

(defn- project-root []
  (or (System/getenv "JOLT_BYTES_ROOT")
      (System/getProperty "user.dir")))

(defn- resource-path [relative]
  (str (project-root) "/test/resources/" relative))

(defn- read-resource [relative]
  (edn/read-string (slurp (resource-path relative))))

(defn- signed [value]
  (unchecked-byte value))

(defn- deterministic-backing [capacity]
  (byte-array
   (map (fn [index]
          (signed (mod (+ (* capacity 31) index) 256)))
        (range capacity))))

(defn- expected-bytes [backing start length]
  (mapv (fn [index]
          (signed (aget backing index)))
        (range start (+ start length))))

(defn- verify-production-surface! []
  (check= '#{window slice copy-into! cursor cursor-window cursor-position
             remaining read-window}
          (set (keys (ns-publics 'jolt.bytes)))
          "the public namespace must contain only the selected production API")

  (let [backing (byte-array [0 127 128 255])
        full (bytes/window backing)
        same-bytes (bytes/window backing)
        middle (bytes/window backing 1 3)
        child (bytes/slice full 1 4)
        tail (bytes/slice child 1)
        empty-tail (bytes/slice full 4 4)
        identity-hash (hash full)
        keyed {full :present}]
    (check= [0 127 -128 -1] (vec full)
            "Window traversal must be signed")
    (check= [127 -128] (vec middle)
            "absolute Window bounds must be half-open")
    (check= [127 -128 -1] (vec child)
            "relative slice must use parent bounds")
    (check= [-128 -1] (vec tail)
            "two-argument slice must extend to the parent end")
    (check= [] (vec empty-tail)
            "empty tail slice must remain in bounds")
    (check= [true true true false false]
            [(seqable? full)
             (counted? full)
             (indexed? full)
             (coll? full)
             (sequential? full)]
            "Window must expose exactly the selected collection shape")
    (check= [true true true true true]
            [(instance? clojure.lang.Seqable full)
             (instance? clojure.lang.Counted full)
             (instance? clojure.lang.Indexed full)
             (instance? clojure.lang.IReduce full)
             (instance? clojure.lang.IReduceInit full)]
            "Window must declare every selected core interface")
    (check= [false false]
            [(instance? clojure.lang.Sequential full)
             (instance? clojure.lang.ILookup full)]
            "Window must not imply unselected collection interfaces")
    (check! (identical? full full)
            "Window must preserve reflexive identity")
    (check! (not (= full same-bytes))
            "separate Window descriptors must not gain content equality")
    (check= 2 (count {full :first same-bytes :second})
            "identity-distinct Windows must remain distinct map keys")
    (check= [-128 :missing]
            [(nth full 2) (nth full 99 :missing)]
            "Indexed access must use signed bytes and a not-found arm")
    (check= [127 127]
            [(nth full 1.9) (nth full 1.9 :missing)]
            "Indexed access must retain the JVM integer-coercion boundary")
    (check! (index-error? #(nth full 99))
            "two-argument nth must throw for an invalid index")
    (check! (throws? #(nth full :not-a-number :missing))
            "Indexed access must reject a non-numeric index before not-found")
    (check= [-2 98]
            [(reduce + full) (reduce + 100 full)]
            "both reduction arities must traverse signed bytes")
    (check= ["0,127,-128,-1" "init,0,127,-128,-1"]
            [(reduce (fn [acc item]
                       (str acc "," item))
                     full)
             (reduce (fn [acc item]
                       (str acc "," item))
                     "init"
                     full)]
            "both reduction arities must preserve traversal order")
    (check= :empty
            (reduce (fn
                      ([] :empty)
                      ([left right] [left right]))
                    (bytes/window backing 0 0))
            "two-argument reduce must call the reducing function at arity zero")
    (check= 127
            (reduce (fn [acc item]
                      (if (= item -128)
                        (reduced acc)
                        (+ acc item)))
                    0
                    full)
            "IReduceInit must honor reduced short-circuiting")
    (aset-byte backing 1 -7)
    (check= -7 (nth child 0)
            "a child Window must observe mutation through the retained alias")
    (check= identity-hash (hash full)
            "Window identity hash must survive backing mutation")
    (check= :present (get keyed full)
            "Window must remain a usable identity key after backing mutation")
    (check= -128 (nth tail 0)
            "nested slices must retain the expected absolute offset"))

  (doseq [[expected thunk]
          [[:invalid-backing #(bytes/window [1 2 3])]
           [:invalid-integer #(bytes/window (byte-array 1) 0.5 1)]
           [:invalid-window-bounds #(bytes/window (byte-array 1) -1 1)]
           [:invalid-window-bounds #(bytes/window (byte-array 1) 1 0)]
           [:invalid-window-bounds #(bytes/window (byte-array 1) 0 2)]
           [:invalid-window #(bytes/slice [1] 0 0)]
           [:invalid-integer #(bytes/slice (bytes/window (byte-array 1))
                                           0 0.5)]
           [:invalid-slice-bounds #(bytes/slice
                                    (bytes/window (byte-array 1)) -1 0)]
           [:invalid-slice-bounds #(bytes/slice
                                    (bytes/window (byte-array 1)) 1 0)]
           [:invalid-slice-bounds #(bytes/slice
                                    (bytes/window (byte-array 1)) 0 2)]]]
    (check= expected (error-reason thunk)
            "Window invalid input must fail explicitly"))

  (let [source-array (byte-array [0 1 2 3 4 5])
        source (bytes/window source-array 1 4)
        target (byte-array [-1 -1 -1 -1 -1 -1])
        returned (bytes/copy-into! source target 2)]
    (check! (identical? target returned)
            "copy-into! must return its mutated target")
    (check= [-1 -1 1 2 3 -1] (vec (bytes/window target))
            "copy-into! must copy the complete Window at the target offset")
    (let [forward (byte-array [0 1 2 3 4 5])
          backward (byte-array [0 1 2 3 4 5])]
      (bytes/copy-into! (bytes/window forward 0 4) forward 1)
      (bytes/copy-into! (bytes/window backward 1 5) backward 0)
      (check= [0 0 1 2 3 5] (vec forward)
              "copy-into! must preserve forward-overlap memmove semantics")
      (check= [1 2 3 4 4 5] (vec backward)
              "copy-into! must preserve backward-overlap memmove semantics"))
    (check! (identical?
             target
             (bytes/copy-into!
              (bytes/window source-array 6 6) target 6))
            "an empty Window may copy at the exact target boundary"))

  (doseq [[expected thunk]
          [[:invalid-window
            #(bytes/copy-into! :not-a-window (byte-array 0))]
           [:invalid-copy-target
            #(bytes/copy-into!
              (bytes/window (byte-array 0)) [])]
           [:invalid-integer
            #(bytes/copy-into!
              (bytes/window (byte-array 0)) (byte-array 0) 0.5)]
           [:invalid-copy-bounds
            #(bytes/copy-into!
              (bytes/window (byte-array 0)) (byte-array 0) -1)]
           [:invalid-copy-bounds
            #(bytes/copy-into!
              (bytes/window (byte-array 1)) (byte-array 1) 1)]
           [:invalid-copy-bounds
            #(bytes/copy-into!
              (bytes/window (byte-array 0))
              (byte-array 0)
              9223372036854775807)]]]
    (check= expected (error-reason thunk)
            "copy-into! invalid input must fail explicitly"))

  (let [view (bytes/window (byte-array [10 20 30 40]))
        original (bytes/cursor view 1)
        success (bytes/read-window original 2)
        failure (bytes/read-window original 9)
        zero (bytes/read-window original 0)
        exact (bytes/read-window (bytes/cursor view 2) 2)
        same-state (bytes/cursor view 1)]
    (check= [false false false false false]
            [(seqable? original)
             (counted? original)
             (indexed? original)
             (coll? original)
             (sequential? original)]
            "Cursor must expose no collection protocols")
    (check= [1 3 1]
            [(bytes/cursor-position original)
             (bytes/remaining original)
             (bytes/remaining (:cursor success))]
            "Cursor position and remaining must be derived from its Window")
    (check! (identical? view (bytes/cursor-window original))
            "Cursor must expose its exact validated Window")
    (check! (not (= original same-state))
            "Cursor equality must not vary structurally by runtime")
    (check= 2 (count {original :first same-state :second})
            "identity-distinct Cursors must remain distinct map keys")
    (check= :ok (:status success)
            "sufficient input must succeed")
    (check= [20 30] (vec (:window success))
            "success must return the exact half-open child Window")
    (check= 3 (bytes/cursor-position (:cursor success))
            "success must advance by exactly the requested size")
    (check! (not (identical? original (:cursor success)))
            "success must return a new immutable Cursor")
    (check= :insufficient-input (:status failure)
            "insufficient input must report its status")
    (check= nil (:window failure)
            "insufficient input must expose no partial Window")
    (check! (identical? original (:cursor failure))
            "insufficient input must return the exact original Cursor")
    (check= [] (vec (:window zero))
            "a zero read must return an empty Window")
    (check= 1 (bytes/cursor-position (:cursor zero))
            "a zero read must preserve the position")
    (check! (not (identical? original (:cursor zero)))
            "a successful zero read still returns a new Cursor")
    (check= [30 40] (vec (:window exact))
            "an exact-tail read must include every remaining byte")
    (check= 0 (bytes/remaining (:cursor exact))
            "an exact-tail read must leave zero remaining")
    (check= :insufficient-input
            (:status
             (bytes/read-window original 9223372036854775807))
            "acceptance must reject an overflow-adjacent size before addition"))

  (doseq [[expected thunk]
          [[:invalid-window #(bytes/cursor [1 2])]
           [:invalid-integer #(bytes/cursor
                               (bytes/window (byte-array 1)) 0.5)]
           [:invalid-cursor-position #(bytes/cursor
                                       (bytes/window (byte-array 1)) -1)]
           [:invalid-cursor-position #(bytes/cursor
                                       (bytes/window (byte-array 1)) 2)]
           [:invalid-cursor #(bytes/cursor-position :not-a-cursor)]
           [:invalid-cursor #(bytes/cursor-window :not-a-cursor)]
           [:invalid-cursor #(bytes/remaining :not-a-cursor)]
           [:invalid-cursor #(bytes/read-window :not-a-cursor 0)]
           [:invalid-integer #(bytes/read-window
                               (bytes/cursor
                                (bytes/window (byte-array 1)))
                               0.5)]
           [:invalid-read-size #(bytes/read-window
                                 (bytes/cursor
                                  (bytes/window (byte-array 1)))
                                 -1)]]]
    (check= expected (error-reason thunk)
            "Cursor invalid input must fail explicitly")))

(defn- copied-model
  [snapshot source-start source-end target-offset]
  (reduce
   (fn [result index]
     (assoc result
            (+ target-offset index)
            (nth snapshot (+ source-start index))))
   snapshot
   (range (- source-end source-start))))

(defn- verify-window-copy! []
  (let [cases (atom 0)]
    (doseq [capacity (range 9)
            source-start (range (inc capacity))
            source-end (range source-start (inc capacity))
            target-offset
            (range (inc (- capacity (- source-end source-start))))]
      (let [backing (deterministic-backing capacity)
            snapshot (vec backing)
            source (bytes/window backing source-start source-end)
            expected
            (copied-model
             snapshot source-start source-end target-offset)
            returned (bytes/copy-into! source backing target-offset)]
        (check! (identical? backing returned)
                "bounded copy must return the target")
        (check= expected (vec backing)
                "bounded overlapping copy disagrees with snapshot semantics")
        (swap! cases inc)))
    {:overlap-cases @cases}))

(defn- verify-window-provenance! [provenance closure oracle]
  (check= :jolt.bytes/window-slice/v1 (:id provenance)
          "Window provenance id changed")
  (check= "d58b619b18f66c5cc05f684043e3d8978c568d81"
          (get-in provenance [:ansatz :source-commit])
          "Window Ansatz source pin changed")
  (check= 2997 (get-in provenance [:ansatz :strict-replay :ok])
          "Window strict replay count changed")
  (check= 0 (get-in provenance [:ansatz :strict-replay :errors])
          "Window strict replay must retain zero errors")
  (check= "cff2b4f0f985e90d3efa71233de7469806091a0999bc7ff34aed10144c7b2758"
          (get-in provenance [:oracle :sha256])
          "Window oracle digest pin changed")
  (check= [969 20349]
          [(:parent-count oracle) (:slice-count oracle)]
          "Window oracle declared counts changed")
  (check= 47 (:count closure)
          "Window accepted proof closure count changed")
  (check= 47 (count (:constants closure))
          "Window proof closure rows changed")
  (check! (every? #(= :safe (:safety %)) (:constants closure))
          "Window proof closure must contain only safe declarations")
  (check! (every? #{:induct :def :ctor :recursor :thm}
                  (map :tag (:constants closure)))
          "Window proof closure must contain only admitted declaration tags")
  (check= [1 0 1 1 1 1 0]
          (let [control (get-in provenance [:controls :buggy-empty-tail])]
            [(:capacity control)
             (:offset control)
             (:length control)
             (:start control)
             (:end control)
             (first (:correct-child control))
             (second (:correct-child control))])
          "Window buggy control witness changed"))

(defn- verify-window-oracle! []
  (let [oracle
        (read-resource
         "jolt/bytes/oracle/window/byte-window-slices-v1.edn")
        provenance
        (read-resource "jolt/bytes/oracle/window/provenance.edn")
        closure
        (read-resource "jolt/bytes/oracle/window/proof-closure-v1.edn")
        backings
        (mapv deterministic-backing
              (range (inc (:capacity-max oracle))))
        parents
        (set (map (fn [[capacity offset length & _]]
                    [capacity offset length])
                  (:rows oracle)))]
    (verify-window-provenance! provenance closure oracle)
    (check= (:slice-count oracle) (count (:rows oracle))
            "Window oracle row count changed")
    (check= (:parent-count oracle) (count parents)
            "Window oracle parent domain is incomplete")
    (doseq [[capacity offset length start end
             child-offset child-length :as row]
            (:rows oracle)]
      (let [backing (nth backings capacity)
            parent (bytes/window backing offset (+ offset length))
            child (bytes/slice parent start end)]
        (check= length (count parent)
                "Window oracle parent length mismatch")
        (check= child-length (count child)
                "Window oracle child length mismatch")
        (check= (expected-bytes backing child-offset child-length)
                (vec child)
                "Window oracle child content/offset mismatch")
        (check! (and (<= offset child-offset)
                     (<= (+ child-offset child-length)
                         (+ offset length))
                     (<= (+ child-offset child-length) capacity))
                "Window oracle child escaped a valid bound"
                {:row row})))
    {:parents (count parents)
     :slices (count (:rows oracle))}))

(defn- verify-cursor-provenance! [provenance closure oracle]
  (check= :jolt.bytes/cursor-read/v1 (:id provenance)
          "Cursor provenance id changed")
  (check= "d58b619b18f66c5cc05f684043e3d8978c568d81"
          (get-in provenance [:ansatz :source-commit])
          "Cursor Ansatz source pin changed")
  (check= 2997 (get-in provenance [:ansatz :strict-replay :ok])
          "Cursor strict replay count changed")
  (check= 0 (get-in provenance [:ansatz :strict-replay :errors])
          "Cursor strict replay must retain zero errors")
  (check=
   "512591bdbd9d4481c76fd9241960c6c6a7490c3f3f42463ef19dcde2c5b3011e"
   (get-in provenance [:oracle :sha256])
   "Cursor oracle digest pin changed")
  (check= [2601 4845]
          [(:read-count oracle) (:composition-count oracle)]
          "Cursor oracle declared counts changed")
  (check= 56 (:count closure)
          "Cursor accepted proof closure count changed")
  (check= 56 (count (:constants closure))
          "Cursor proof closure rows changed")
  (check! (every? #(= :safe (:safety %)) (:constants closure))
          "Cursor proof closure must contain only safe declarations")
  (check! (every? #{:induct :def :ctor :recursor :thm}
                  (map :tag (:constants closure)))
          "Cursor proof closure must contain only admitted declaration tags")
  (check= :unsat
          (get-in provenance [:controls :corrected-violation-query :result])
          "Cursor corrected violation control changed")
  (check= [:sat :sat]
          [(get-in provenance [:controls :buggy-failure-consumes :result])
           (get-in provenance [:controls :buggy-exclusive-boundary :result])]
          "Cursor buggy controls must retain witnesses"))

(defn- verify-cursor-read!
  [backings
   [limit position size accepted? _ committed-position
    remaining-before remaining-after read-start read-end :as row]]
  (let [backing (nth backings limit)
        view (bytes/window backing)
        original (bytes/cursor view position)
        result (bytes/read-window original size)
        expected-status (if accepted? :ok :insufficient-input)]
    (check= expected-status (:status result)
            "Cursor oracle acceptance mismatch")
    (check= remaining-before (bytes/remaining original)
            "Cursor oracle pre-state remaining mismatch")
    (check= committed-position
            (bytes/cursor-position (:cursor result))
            "Cursor oracle committed position mismatch")
    (check= remaining-after
            (bytes/remaining (:cursor result))
            "Cursor oracle post-state remaining mismatch")
    (if accepted?
      (do
        (check= (expected-bytes backing read-start (- read-end read-start))
                (vec (:window result))
                "Cursor oracle successful span mismatch")
        (check! (not (identical? original (:cursor result)))
                "Cursor oracle success must produce a new Cursor"))
      (do
        (check= nil (:window result)
                "Cursor oracle failure exposed a partial Window")
        (check! (identical? original (:cursor result))
                "Cursor oracle failure did not preserve the original Cursor")))
    row))

(defn- verify-cursor-composition!
  [backings
   [limit position first-size second-size
    after-first after-second remaining-after :as row]]
  (let [view (bytes/window (nth backings limit))
        original (bytes/cursor view position)
        first-result (bytes/read-window original first-size)
        second-result
        (bytes/read-window (:cursor first-result) second-size)
        combined-result
        (bytes/read-window original (+ first-size second-size))]
    (check= :ok (:status first-result)
            "Cursor composition first read was rejected")
    (check= :ok (:status second-result)
            "Cursor composition second read was rejected")
    (check= :ok (:status combined-result)
            "Cursor composition combined read was rejected")
    (check= after-first
            (bytes/cursor-position (:cursor first-result))
            "Cursor composition first position mismatch")
    (check= [after-second after-second]
            [(bytes/cursor-position (:cursor second-result))
             (bytes/cursor-position (:cursor combined-result))]
            "Cursor sequential and combined positions differ")
    (check= [remaining-after remaining-after]
            [(bytes/remaining (:cursor second-result))
             (bytes/remaining (:cursor combined-result))]
            "Cursor sequential and combined remaining counts differ")
    (check= (vec (:window combined-result))
            (vec
             (concat
              (vec (:window first-result))
              (vec (:window second-result))))
            "Cursor split Windows do not concatenate to the combined Window")
    row))

(defn- verify-cursor-oracle! []
  (let [oracle
        (read-resource
         "jolt/bytes/oracle/cursor/byte-cursor-reads-v1.edn")
        provenance
        (read-resource "jolt/bytes/oracle/cursor/provenance.edn")
        closure
        (read-resource
         "jolt/bytes/oracle/cursor/cursor-proof-closure-v1.edn")
        backings
        (mapv deterministic-backing
              (range (inc (:limit-max oracle))))]
    (verify-cursor-provenance! provenance closure oracle)
    (check= (:read-count oracle) (count (:read-rows oracle))
            "Cursor read oracle row count changed")
    (check= (:composition-count oracle)
            (count (:composition-rows oracle))
            "Cursor composition oracle row count changed")
    (doseq [row (:read-rows oracle)]
      (verify-cursor-read! backings row))
    (doseq [row (:composition-rows oracle)]
      (verify-cursor-composition! backings row))
    {:reads (count (:read-rows oracle))
     :compositions (count (:composition-rows oracle))}))

(defn- verify-source-manifest! []
  (let [manifest
        (read-resource "jolt/bytes/oracle/sources.edn")]
    (check= :jolt.bytes/oracle-sources-v1 (:schema manifest)
            "oracle source manifest schema changed")
    (check=
     "e970912ef70895169ef146ccfc857ac16d8f29d3"
     (get-in manifest [:source :commit])
     "oracle source worktree pin changed")
    (check=
     #{{:path
        "spikes/ansatz-window-oracle/src/jolt/spike/ansatz_window_oracle.clj"
        :sha256
        "f2804e5b0faa32fc48cbe594b70bb2ada96345d4f5844d3ba7d9c62c2173300d"}
       {:path
        "spikes/ansatz-cursor-oracle/src/jolt/spike/ansatz_cursor_oracle.clj"
        :sha256
        "f7b44ac40a75d706d4377d85724c75f13ecfd23cf2bdd72a9644246d25e5f9c0"}
       {:path
        "spikes/ansatz-cursor-oracle/portable-src/jolt/bytes/cursor_oracle.cljc"
        :sha256
        "00871ddf089b906ba5533c4dee308a042a345996f82ce485483e8deb1693e909"}}
     (set (get-in manifest [:source :canonical-generators]))
     "canonical Ansatz source digest set changed")
    (check= 6 (count (:files manifest))
            "oracle source manifest must cover every vendored artifact")
    (check=
     #{"cff2b4f0f985e90d3efa71233de7469806091a0999bc7ff34aed10144c7b2758"
       "3932f3ffebbdefcd7d567fbc472695c98c14529a041dcaa5d611069080afefed"
       "c40587bcd683117ba78d57388aff9969c7f67937be8710ebace60e93cfb6b82b"
       "512591bdbd9d4481c76fd9241960c6c6a7490c3f3f42463ef19dcde2c5b3011e"
       "ba15519ffd3b92b638ba63564e2c24b07e3ece7dce9c539f061f361e683384ca"
       "46ab4eeff02acaced2cb660ca6a45aa12c9304f87314648ce71db2ebd1ebfaa9"}
     (set (map :sha256 (:files manifest)))
     "oracle source digest set changed")
    manifest))

(defn- run-suite! [runtime]
  (reset! assertion-count 0)
  (verify-source-manifest!)
  (verify-production-surface!)
  (let [window-result (verify-window-oracle!)
        cursor-result (verify-cursor-oracle!)
        copy-result (verify-window-copy!)]
    {:status :verified
     :runtime (keyword runtime)
     :assertions @assertion-count
     :window window-result
     :cursor cursor-result
     :copy copy-result}))

(defn -main [& [runtime]]
  (try
    (println (pr-str (run-suite! (or runtime "unknown"))))
    (flush)
    (System/exit 0)
    (catch Throwable error
      (println
       (pr-str
        {:status :failed
         :runtime (keyword (or runtime "unknown"))
         :assertions @assertion-count
         :message (ex-message error)
         :data (ex-data error)}))
      (flush)
      (System/exit 1))))
