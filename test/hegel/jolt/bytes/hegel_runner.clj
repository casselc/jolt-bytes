(ns jolt.bytes.hegel-runner
  (:require [hegel.core :as h]
            [hegel.generator :as g]
            [hegel.stateful :as hs]
            [jolt.bytes :as bytes]))

(defn- fail!
  [origin message data]
  (throw (ex-info message (assoc data :hegel/origin origin))))

(defn- require-passed!
  [label result]
  (when-not (and (:passed? result) (not (:flaky? result)))
    (throw
     (ex-info "jolt.bytes Hegel property failed"
              {:label label :result result})))
  result)

(defn- signed-octet [octet]
  (if (> octet 127) (- octet 256) octet))

(defn- unsigned-array [backing]
  (mapv #(bit-and (long %) 0xff) (seq backing)))

(defn- snapshot-copy [model source-start source-end target-offset]
  (let [snapshot model]
    (reduce
     (fn [result index]
       (assoc result
              (+ target-offset index)
              (nth snapshot (+ source-start index))))
     model
     (range (- source-end source-start)))))

(defn- window-property! []
  (require-passed!
   :window
   (h/run-test!
    {:test-cases 500
     :seed 20260724
     :name "jolt.bytes/window-slice-containment/v1"
     :database ""
     :verbosity :quiet
     :report-multiple-failures? true}
    (fn [_]
      (g/let [capacity (g/integer 0 256)
              octets (g/vector {:size capacity} (g/octet))
              offset (g/integer 0 capacity)
              length (g/integer 0 (- capacity offset))
              start (g/integer 0 length)
              end (g/integer start length)]
        (let [backing (byte-array (mapv unchecked-byte octets))
              parent (bytes/window backing offset (+ offset length))
              child (bytes/slice parent start end)
              expected
              (mapv signed-octet
                    (subvec octets
                            (+ offset start)
                            (+ offset end)))]
          (when-not (= (- end start) (count child))
            (fail! "jolt.bytes/window-slice:length"
                   "slice length disagrees with proved geometry"
                   {:expected (- end start)
                    :actual (count child)}))
          (when-not (= expected (vec child))
            (fail! "jolt.bytes/window-slice:contents"
                   "slice traversal disagrees with proved geometry"
                   {:expected expected
                    :actual (vec child)}))
          (when (pos? (count child))
            (let [replacement (if (zero? (nth child 0)) 1 0)]
              (aset-byte backing (+ offset start) replacement)
              (when-not (= replacement (nth child 0))
                (fail! "jolt.bytes/window-slice:backing-alias"
                       "slice does not observe its shared backing"
                       {:replacement replacement}))))))))))

(defn- nested-window-property! []
  (require-passed!
   :nested-window
   (h/run-test!
    {:test-cases 500
     :seed 20260726
     :name "jolt.bytes/window-nested-slice-containment/v1"
     :database ""
     :verbosity :quiet}
    (fn [_]
      (g/let [capacity (g/integer 0 256)
              octets (g/vector {:size capacity} (g/octet))
              offset (g/integer 0 capacity)
              length (g/integer 0 (- capacity offset))
              outer-start (g/integer 0 length)
              outer-end (g/integer outer-start length)
              inner-start (g/integer 0 (- outer-end outer-start))
              inner-end
              (g/integer inner-start (- outer-end outer-start))]
        (let [backing (byte-array (mapv unchecked-byte octets))
              parent (bytes/window backing offset (+ offset length))
              outer (bytes/slice parent outer-start outer-end)
              inner (bytes/slice outer inner-start inner-end)
              absolute-start (+ offset outer-start inner-start)
              absolute-end (+ offset outer-start inner-end)
              expected
              (mapv signed-octet
                    (subvec octets absolute-start absolute-end))]
          (when-not (= expected (vec inner))
            (fail! "jolt.bytes/window-slice:nested-contents"
                   "nested slice escaped or used the wrong relative origin"
                   {:capacity capacity
                    :offset offset
                    :length length
                    :outer [outer-start outer-end]
                    :inner [inner-start inner-end]
                    :expected expected
                    :actual (vec inner)}))))))))

(defn- invalid-input-property! []
  (require-passed!
   :invalid-inputs
   (h/run-test!
    {:test-cases 500
     :seed 20260727
     :name "jolt.bytes/window-invalid-input-classes/v1"
     :database ""
     :verbosity :quiet}
    (fn [_]
      (g/let [capacity (g/integer 0 256)
              kind (g/integer 0 8)]
        (let [backing (byte-array capacity)
              view (bytes/window backing)
              cursor (bytes/cursor view)
              expected
              (nth [:invalid-backing
                    :invalid-integer
                    :invalid-window-bounds
                    :invalid-window-bounds
                    :invalid-window-bounds
                    :invalid-slice-bounds
                    :invalid-slice-bounds
                    :invalid-slice-bounds
                    :invalid-read-size]
                   kind)
              thunk
              (case kind
                0 #(bytes/window [])
                1 #(bytes/window backing 0.5 capacity)
                2 #(bytes/window backing -1 capacity)
                3 #(bytes/window backing 1 0)
                4 #(bytes/window backing 0 (inc capacity))
                5 #(bytes/slice view -1 0)
                6 #(bytes/slice view 1 0)
                7 #(bytes/slice view 0 (inc capacity))
                8 #(bytes/read-window cursor -1))
              actual
              (try
                (thunk)
                :did-not-throw
                (catch Throwable error
                  (:jolt.bytes/error (ex-data error))))]
          (when-not (= expected actual)
            (fail! "jolt.bytes/invalid-input:class"
                   "invalid input did not fail with its selected class"
                   {:capacity capacity
                    :kind kind
                    :expected expected
                    :actual actual}))))))))

(defn- cursor-transition-property! []
  (require-passed!
   :cursor-transition
   (h/run-test!
    {:test-cases 500
     :seed 20260725
     :name "jolt.bytes/cursor-read-transition/v1"
     :database ""
     :verbosity :quiet
     :report-multiple-failures? true}
    (fn [_]
      (g/let [limit (g/integer 0 256)
              octets (g/vector {:size limit} (g/octet))
              position (g/integer 0 limit)
              size (g/integer 0 256)]
        (let [backing (byte-array (mapv unchecked-byte octets))
              view (bytes/window backing)
              original (bytes/cursor view position)
              result (bytes/read-window original size)
              remaining (- limit position)
              accepted? (<= size remaining)
              expected-status (if accepted? :ok :insufficient-input)]
          (when-not (= expected-status (:status result))
            (fail! "jolt.bytes/cursor-read:status"
                   "runtime acceptance disagrees with the natural model"
                   {:limit limit
                    :position position
                    :size size
                    :expected expected-status
                    :actual (:status result)}))
          (if accepted?
            (let [next-position (+ position size)
                  expected (subvec octets position next-position)]
              (when-not (= next-position
                           (bytes/cursor-position (:cursor result)))
                (fail! "jolt.bytes/cursor-read:position"
                       "successful Cursor did not advance exactly"
                       {:expected next-position
                        :actual
                        (bytes/cursor-position (:cursor result))}))
              (when-not (= (- remaining size)
                           (bytes/remaining (:cursor result)))
                (fail! "jolt.bytes/cursor-read:remaining"
                       "successful Cursor has the wrong remaining count"
                       {:expected (- remaining size)
                        :actual (bytes/remaining (:cursor result))}))
              (when-not
               (= expected (mapv #(bit-and % 0xff) (:window result)))
                (fail! "jolt.bytes/cursor-read:span"
                       "successful read returned the wrong Window"
                       {:expected expected
                        :actual
                        (mapv #(bit-and % 0xff) (:window result))})))
            (do
              (when (some? (:window result))
                (fail! "jolt.bytes/cursor-read:partial-window"
                       "failed read exposed a partial Window"
                       {:actual (:window result)}))
              (when-not (identical? original (:cursor result))
                (fail! "jolt.bytes/cursor-read:failure-atomicity"
                       "failed read did not return the exact original Cursor"
                       {:position position
                        :size size}))))))))))

(defn- cursor-composition-property! []
  (require-passed!
   :cursor-composition
   (h/run-test!
    {:test-cases 500
     :seed 20260725
     :name "jolt.bytes/cursor-read-composition/v1"
     :database ""
     :verbosity :quiet}
    (fn [_]
      (g/let [limit (g/integer 0 256)
              octets (g/vector {:size limit} (g/octet))
              position (g/integer 0 limit)
              first-size (g/integer 0 (- limit position))
              second-size
              (g/integer 0 (- limit position first-size))]
        (let [original
              (bytes/cursor
               (bytes/window (byte-array (mapv unchecked-byte octets)))
               position)
              first-result
              (bytes/read-window original first-size)
              second-result
              (bytes/read-window (:cursor first-result) second-size)
              combined-result
              (bytes/read-window original (+ first-size second-size))]
          (when-not
           (= (bytes/cursor-position (:cursor second-result))
              (bytes/cursor-position (:cursor combined-result)))
            (fail! "jolt.bytes/cursor-read:composition-position"
                   "sequential and combined reads end at different positions"
                   {:position position
                    :first-size first-size
                    :second-size second-size}))
          (when-not
           (= (vec (:window combined-result))
              (vec
               (concat
                (vec (:window first-result))
                (vec (:window second-result)))))
            (fail! "jolt.bytes/cursor-read:split-contents"
                   "split Window contents do not concatenate"
                   {:position position
                    :first-size first-size
                    :second-size second-size}))))))))

(defn- copy-overlap-property! []
  (require-passed!
   :copy-overlap
   (h/run-test!
    {:test-cases 500
     :seed 20260729
     :name "jolt.bytes/window-copy-overlap/v1"
     :database ""
     :verbosity :quiet}
    (fn [_]
      (g/let [capacity (g/integer 0 256)
              octets (g/vector {:size capacity} (g/octet))
              source-start (g/integer 0 capacity)
              source-end (g/integer source-start capacity)
              target-offset
              (g/integer
               0
               (- capacity (- source-end source-start)))]
        (let [backing (byte-array (mapv unchecked-byte octets))
              snapshot (vec octets)
              source (bytes/window backing source-start source-end)
              expected
              (snapshot-copy
               snapshot source-start source-end target-offset)
              returned (bytes/copy-into! source backing target-offset)
              actual (unsigned-array backing)]
          (when-not (identical? backing returned)
            (fail! "jolt.bytes/window-copy:return-target"
                   "copy did not return its mutated target"
                   {:capacity capacity
                    :source [source-start source-end]
                    :target-offset target-offset}))
          (when-not (= expected actual)
            (fail! "jolt.bytes/window-copy:overlap"
                   "overlapping copy disagrees with snapshot semantics"
                   {:capacity capacity
                    :source [source-start source-end]
                    :target-offset target-offset
                    :expected expected
                    :actual actual}))))))))

(defn- check-composition-state! [state]
  (let [{:keys [backing model view cursor offset length]} state
        position (bytes/cursor-position cursor)
        actual-backing (unsigned-array backing)
        actual-window (mapv #(bit-and (long %) 0xff) view)
        expected-window (subvec model offset (+ offset length))]
    (when-not (= model actual-backing)
      (fail! "jolt.bytes/stateful-composition:backing"
             "mutable backing diverged from snapshot-copy model"
             {:expected model
              :actual actual-backing}))
    (when-not (= expected-window actual-window)
      (fail! "jolt.bytes/stateful-composition:window"
             "aliased Window diverged after a state transition"
             {:offset offset
              :length length
              :expected expected-window
              :actual actual-window}))
    (when-not (identical? view (bytes/cursor-window cursor))
      (fail! "jolt.bytes/stateful-composition:cursor-window"
             "Cursor stopped referring to the selected Window"
             {:offset offset :length length}))
    (when-not
     (and (<= 0 position)
          (<= position length)
          (= (- length position) (bytes/remaining cursor)))
      (fail! "jolt.bytes/stateful-composition:cursor-position"
             "Cursor position or remaining count escaped its Window"
             {:length length
              :position position
              :remaining (bytes/remaining cursor)}))
    true))

(defn- stateful-composition-property! []
  (let [observed (atom [])
        result
        (require-passed!
         :stateful-composition
         (h/run-test!
          {:test-cases 300
           :seed 20260730
           :name "jolt.bytes/window-cursor-copy-state-machine/v1"
           :database ""
           :verbosity :quiet}
          (fn [_]
            (g/let [capacity (g/integer 0 128)
                    octets (g/vector {:size capacity} (g/octet))
                    offset (g/integer 0 capacity)
                    length (g/integer 0 (- capacity offset))
                    position (g/integer 0 length)]
              (let [backing (byte-array (mapv unchecked-byte octets))
                    view (bytes/window backing offset (+ offset length))
                    final
                    (hs/run!
                     {:initial-state
                      {:backing backing
                       :model octets
                       :capacity capacity
                       :view view
                       :cursor (bytes/cursor view position)
                       :offset offset
                       :length length
                       :copied? false
                       :read-after-copy? false
                       :slice-after-copy? false}
                      :rules
                      [(hs/rule
                        :copy
                        (fn [{:keys [backing model capacity] :as state}]
                          (let [source-start
                                (h/draw! (g/integer 0 capacity))
                                source-end
                                (h/draw!
                                 (g/integer source-start capacity))
                                target-offset
                                (h/draw!
                                 (g/integer
                                  0
                                  (- capacity
                                     (- source-end source-start))))
                                source
                                (bytes/window
                                 backing source-start source-end)
                                returned
                                (bytes/copy-into!
                                 source backing target-offset)]
                            (when-not (identical? backing returned)
                              (fail!
                               "jolt.bytes/stateful-composition:copy-return"
                               "copy did not return its mutable target"
                               {:source [source-start source-end]
                                :target-offset target-offset}))
                            (assoc
                             state
                             :model
                             (snapshot-copy
                              model source-start source-end target-offset)
                             :copied? true))))
                       (hs/rule
                        :read
                        (fn [{:keys [model cursor offset copied?]
                              :as state}]
                          (let [position
                                (bytes/cursor-position cursor)
                                size
                                (h/draw!
                                 (g/integer 0 (bytes/remaining cursor)))
                                result (bytes/read-window cursor size)
                                expected
                                (subvec model
                                        (+ offset position)
                                        (+ offset position size))
                                actual
                                (mapv #(bit-and (long %) 0xff)
                                      (:window result))]
                            (when-not
                             (and (= :ok (:status result))
                                  (= expected actual))
                              (fail!
                               "jolt.bytes/stateful-composition:read"
                               "accepted read disagreed with the mutated model"
                               {:position position
                                :size size
                                :expected expected
                                :actual actual
                                :status (:status result)}))
                            (assoc
                             state
                             :cursor (:cursor result)
                             :read-after-copy?
                             (or (:read-after-copy? state) copied?)))))
                       (hs/rule
                        :failed-read
                        (fn [{:keys [cursor] :as state}]
                          (let [size
                                (+ (bytes/remaining cursor)
                                   (h/draw! (g/integer 1 32)))
                                result (bytes/read-window cursor size)]
                            (when-not
                             (and (= :insufficient-input (:status result))
                                  (nil? (:window result))
                                  (identical? cursor (:cursor result)))
                              (fail!
                               "jolt.bytes/stateful-composition:failed-read"
                               "failed read was not atomic"
                               {:size size
                                :status (:status result)}))
                            state)))
                       (hs/rule
                        :slice
                        (fn [{:keys [view offset length copied?]
                              :as state}]
                          (let [start (h/draw! (g/integer 0 length))
                                end (h/draw! (g/integer start length))
                                child (bytes/slice view start end)
                                child-length (- end start)
                                position
                                (h/draw! (g/integer 0 child-length))]
                            (assoc
                             state
                             :view child
                             :cursor (bytes/cursor child position)
                             :offset (+ offset start)
                             :length child-length
                             :slice-after-copy?
                             (or (:slice-after-copy? state) copied?)))))
                       ]
                      :invariants
                      [(hs/invariant
                        :model-matches-runtime
                        check-composition-state!)]})]
                (swap!
                 observed conj
                 (select-keys
                  final
                  [:copied? :read-after-copy? :slice-after-copy?])))))))]
    (when-not (and (some :read-after-copy? @observed)
                   (some :slice-after-copy? @observed))
      (throw
       (ex-info
        "stateful byte composition did not cover post-copy consumers"
        {:observed @observed})))
    result))

(defn- window-shrink-control! []
  (let [result
        (h/run-test!
         {:test-cases 100
          :seed 20260724
          :name "jolt.bytes/window-slice-shrink-control/v1"
          :database ""
          :verbosity :quiet}
         (fn [_]
           (g/let [capacity (g/integer 1 256)
                   offset (g/integer 0 (dec capacity))
                   length (g/integer 1 (- capacity offset))
                   start (g/integer 1 length)
                   minimum-end (max start (inc (- length start)))
                   end (g/integer minimum-end length)]
             (let [case {:capacity capacity
                         :offset offset
                         :length length
                         :start start
                         :end end}
                   parent-end (+ offset length)
                   buggy-child-end (+ offset start end)]
               (when (> buggy-child-end parent-end)
                 (fail! "jolt.bytes/window-slice:buggy-shrink-control"
                        "deliberately buggy child escapes"
                        {:case case}))))))]
    (when (:passed? result)
      (throw (ex-info "Window buggy shrink control unexpectedly passed" {})))
    (when (:flaky? result)
      (throw
       (ex-info "Window buggy shrink control was flaky"
                {:result result})))
    (let [failure (first (:failures result))
          minimized-case (-> failure :exception ex-data :case)]
      (when-not
       (and (:reproduced? failure)
            (= {:capacity 1
                :offset 0
                :length 1
                :start 1
                :end 1}
               minimized-case))
        (throw
         (ex-info "Window buggy shrink control found a different minimum"
                  {:actual minimized-case :failure failure}))))
    result))

(defn- cursor-shrink-control! []
  (let [result
        (h/run-test!
         {:test-cases 100
          :seed 20260725
          :name "jolt.bytes/cursor-failure-atomicity-shrink-control/v1"
          :database ""
          :verbosity :quiet}
         (fn [_]
           (g/let [limit (g/integer 0 256)
                   position (g/integer 0 limit)
                   overshoot (g/integer 1 256)]
             (let [size (+ (- limit position) overshoot)
                   buggy-position (+ position size)
                   case {:limit limit
                         :position position
                         :size size}]
               (when-not (= position buggy-position)
                 (fail! "jolt.bytes/cursor-read:buggy-failure-consumes"
                        "deliberately buggy failure consumed input"
                        {:case case}))))))]
    (when (:passed? result)
      (throw (ex-info "Cursor buggy shrink control unexpectedly passed" {})))
    (when (:flaky? result)
      (throw
       (ex-info "Cursor buggy shrink control was flaky"
                {:result result})))
    (let [failure (first (:failures result))
          minimized-case (-> failure :exception ex-data :case)]
      (when-not
       (and (:reproduced? failure)
            (= {:limit 0 :position 0 :size 1} minimized-case))
        (throw
         (ex-info "Cursor buggy shrink control found a different minimum"
                  {:actual minimized-case :failure failure}))))
    result))

(defn- stateful-overlap-control! []
  (let [result
        (h/run-test!
         {:test-cases 100
          :seed 20260730
          :name "jolt.bytes/stateful-forward-copy-control/v1"
          :database ""
          :verbosity :quiet
          :report-multiple-failures? false}
         (fn [_]
           (let [backing (byte-array [0 1 2])]
             (hs/run!
              {:initial-state {:backing backing :model [0 1 2]}
               :rules
               [(hs/rule
                 :copy-forward
                 (fn [{:keys [backing model] :as state}]
                   (bytes/copy-into!
                    (bytes/window backing 0 2) backing 1)
                   ;; Deliberately read each next source byte from the already
                   ;; mutated model. This is memcpy-shaped forward overlap,
                   ;; not the required snapshot/memmove semantics.
                   (assoc
                    state
                    :model
                    (reduce
                     (fn [result index]
                       (assoc result (inc index) (nth result index)))
                     model
                     (range 2)))))]
               :invariants
               [(hs/invariant
                 :model-matches-runtime
                 (fn [{:keys [backing model]}]
                   (= model (unsigned-array backing))))]}))))]
    (when (:passed? result)
      (throw
       (ex-info "Stateful overlap control unexpectedly passed" {})))
    (when (:flaky? result)
      (throw
       (ex-info "Stateful overlap control was flaky"
                {:result result})))
    (let [failure (first (:failures result))
          trace (-> failure :exception ex-data ::hs/trace)]
      (when-not
       (and (:reproduced? failure)
            (= [:copy-forward] trace))
        (throw
         (ex-info "Stateful overlap control found a different trace"
                  {:actual trace :failure failure}))))
    result))

(defn -main [& _]
  (try
    (let [window (window-property!)
          nested-window (nested-window-property!)
          invalid-inputs (invalid-input-property!)
          cursor-transition (cursor-transition-property!)
          cursor-composition (cursor-composition-property!)
          copy-overlap (copy-overlap-property!)
          stateful-composition (stateful-composition-property!)
          window-control (window-shrink-control!)
          cursor-control (cursor-shrink-control!)
          stateful-control (stateful-overlap-control!)]
      (println
       (pr-str
        {:status :verified
         :runtime :jolt-hegel
         :window-cases (:valid-test-cases window)
         :nested-window-cases (:valid-test-cases nested-window)
         :invalid-input-cases (:valid-test-cases invalid-inputs)
         :cursor-transition-cases (:valid-test-cases cursor-transition)
         :cursor-composition-cases (:valid-test-cases cursor-composition)
         :copy-overlap-cases (:valid-test-cases copy-overlap)
         :stateful-composition-cases
         (:valid-test-cases stateful-composition)
         :window-shrink-minimum
         (-> window-control :failures first :exception ex-data :case)
         :window-shrink-flaky? (:flaky? window-control)
         :cursor-shrink-minimum
         (-> cursor-control :failures first :exception ex-data :case)
         :cursor-shrink-flaky? (:flaky? cursor-control)
         :stateful-overlap-control-trace
         (-> stateful-control :failures first :exception ex-data ::hs/trace)
         :stateful-overlap-control-flaky?
         (:flaky? stateful-control)}))
      (flush)
      (System/exit 0))
    (catch Throwable error
      (println
       (pr-str
        {:status :failed
         :message (ex-message error)
         :data (ex-data error)}))
      (flush)
      (System/exit 1))))
