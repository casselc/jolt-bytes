(ns jolt.spike.cursor-oracle-hegel-gate
  (:require [hegel.core :as h]
            [hegel.generator :as g]
            [jolt.bytes.cursor-oracle :as cursor]))

(defn- fail! [origin message data]
  (throw (ex-info message (assoc data :hegel/origin origin))))

(defn- require-passed! [label result]
  (when-not (and (:passed? result) (not (:flaky? result)))
    (throw
     (ex-info "portable-reference Hegel property failed"
              {:label label :result result})))
  result)

(defn- transition-property! []
  (require-passed!
   :transition
   (h/run-test!
    {:test-cases 500
     :seed 20260725
     :name "jolt.bytes/cursor-portable-transition/v1"
     :database ""
     :verbosity :quiet
     :report-multiple-failures? true}
    (fn [_]
      (g/let [limit (g/integer 0 256)
              position (g/integer 0 limit)
              size (g/integer 0 256)]
        (let [remaining (- limit position)
              accepted? (<= size remaining)
              actual (cursor/read-step limit position size)]
          (when-not (= accepted? (:accepted? actual))
            (fail! "jolt.bytes/cursor-portable:acceptance"
                   "inclusive acceptance mismatch"
                   {:limit limit :position position :size size}))
          (if accepted?
            (when-not
             (= {:accepted? true
                 :position (+ position size)
                 :remaining (- remaining size)
                 :span [position (+ position size)]}
                actual)
              (fail! "jolt.bytes/cursor-portable:success"
                     "successful transition mismatch"
                     {:limit limit
                      :position position
                      :size size
                      :actual actual}))
            (when-not
             (= {:accepted? false
                 :position position
                 :remaining remaining
                 :span nil}
                actual)
              (fail! "jolt.bytes/cursor-portable:failure-atomicity"
                     "failed transition consumed input"
                     {:limit limit
                      :position position
                      :size size
                      :actual actual})))))))))

(defn- composition-property! []
  (require-passed!
   :composition
   (h/run-test!
    {:test-cases 500
     :seed 20260725
     :name "jolt.bytes/cursor-portable-composition/v1"
     :database ""
     :verbosity :quiet}
    (fn [_]
      (g/let [limit (g/integer 0 256)
              position (g/integer 0 limit)
              first-size (g/integer 0 (- limit position))
              second-size
              (g/integer 0 (- limit position first-size))]
        (let [first-result
              (cursor/read-step limit position first-size)
              second-result
              (cursor/read-step
               limit (:position first-result) second-size)
              combined-result
              (cursor/read-step
               limit position (+ first-size second-size))]
          (when-not
           (= [(:position second-result)
               (:remaining second-result)]
              [(:position combined-result)
               (:remaining combined-result)])
            (fail! "jolt.bytes/cursor-portable:composition"
                   "sequential and combined transitions disagree"
                   {:limit limit
                    :position position
                    :first-size first-size
                    :second-size second-size}))
          (when-not
           (= [position (:position first-result)]
              (:span first-result))
            (fail! "jolt.bytes/cursor-portable:first-split"
                   "first split span mismatch"
                   {:first first-result}))
          (when-not
           (= [(:position first-result) (:position second-result)]
              (:span second-result))
            (fail! "jolt.bytes/cursor-portable:second-split"
                   "second split span mismatch"
                   {:second second-result}))
          (when-not
           (= [position (:position combined-result)]
              (:span combined-result))
            (fail! "jolt.bytes/cursor-portable:combined-span"
                   "combined span mismatch"
                   {:combined combined-result}))))))))

(defn- shrink-control! []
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
                   ;; Deliberate bug: failure commits the arithmetic next
                   ;; position instead of preserving the immutable cursor.
                   buggy-position (+ position size)
                   case {:limit limit
                         :position position
                         :size size}]
               (when-not (= position buggy-position)
                 (fail! "jolt.bytes/cursor-portable:buggy-failure-consumes"
                        "deliberately buggy failure consumed input"
                        {:case case}))))))]
    (when (:passed? result)
      (throw (ex-info "buggy shrink control unexpectedly passed" {})))
    (when (:flaky? result)
      (throw
       (ex-info "buggy shrink control was flaky" {:result result})))
    (let [failure (first (:failures result))
          minimized-case
          (-> failure :exception ex-data :case)]
      (when-not (and (:reproduced? failure)
                     (= {:limit 0 :position 0 :size 1}
                        minimized-case))
        (throw
         (ex-info "buggy shrink control found a different minimum"
                  {:actual minimized-case :failure failure}))))
    result))

(defn -main [& _]
  (try
    (let [transition (transition-property!)
          composition (composition-property!)
          shrink (shrink-control!)]
      (println
       (pr-str
        {:status :verified
         :runtime :jolt-hegel
         :transition-cases (:valid-test-cases transition)
         :composition-cases (:valid-test-cases composition)
         :shrink-minimum
         (-> shrink :failures first :exception ex-data :case)
         :shrink-flaky? (:flaky? shrink)}))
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
