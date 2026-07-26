(ns jolt.cursor-property-test
  "PENDING: this file is intentionally outside every classpath.

  It records the supported jolt-hegel property and shrink-control shape for the
  narrow immutable Cursor contract. Move it into the real jolt.bytes test suite
  only after that namespace has Window, Cursor, `cursor-position`, and
  `read-window`. The result-map spelling below is provisional API, not a frozen
  implementation decision."
  (:require [clojure.test :refer [deftest]]
            [hegel.clojure-test :refer [with]]
            [hegel.core :as h]
            [hegel.generator :as g]
            [jolt.bytes :as bytes]))

(defn- fail! [origin message data]
  (throw (ex-info message (assoc data :hegel/origin origin))))

(defn- model-read [limit position size]
  (let [remaining (- limit position)]
    (if (<= size remaining)
      {:status :ok
       :position (+ position size)
       :remaining (- remaining size)
       :span [position (+ position size)]}
      {:status :insufficient-input
       :position position
       :remaining remaining
       :span nil})))

(deftest cursor-reads-follow-proved-transition
  (with {:test-cases 500
         :seed 20260725
         :name "jolt.bytes/cursor-read-transition/v1"
         :database ""
         :verbosity :quiet
         :report-multiple-failures? true}
    [limit (g/integer 0 256)
     octets (g/vector {:size limit} (g/octet))
     position (g/integer 0 limit)
     size (g/integer 0 256)]
    (let [backing (byte-array (mapv unchecked-byte octets))
          window (bytes/window backing 0 limit)
          original (bytes/cursor window position)
          result (bytes/read-window original size)
          model (model-read limit position size)]
      (h/fprn :case {:limit limit :position position :size size})
      (when-not (= (:status model) (:status result))
        (fail! "jolt.bytes/cursor-read:status"
               "runtime acceptance disagrees with the oracle"
               {:expected (:status model) :actual (:status result)}))
      (when-not (= (:position model)
                   (bytes/cursor-position (:cursor result)))
        (fail! "jolt.bytes/cursor-read:position"
               "runtime cursor position disagrees with the oracle"
               {:expected (:position model)
                :actual
                (bytes/cursor-position (:cursor result))}))
      (when-not (= (:remaining model) (bytes/remaining (:cursor result)))
        (fail! "jolt.bytes/cursor-read:remaining"
               "runtime remaining count disagrees with the oracle"
               {:expected (:remaining model)
                :actual (bytes/remaining (:cursor result))}))
      (if (= :ok (:status model))
        (let [[start end] (:span model)
              expected (subvec octets start end)]
          (when-not (= expected
                       (mapv #(bit-and % 0xff) (:window result)))
            (fail! "jolt.bytes/cursor-read:span"
                   "runtime returned the wrong byte window"
                   {:expected expected
                    :actual
                    (mapv #(bit-and % 0xff) (:window result))})))
        (do
          (when (some? (:window result))
            (fail! "jolt.bytes/cursor-read:partial-window"
                   "failed read exposed a partial window"
                   {:actual (:window result)}))
          (when-not (= original (:cursor result))
            (fail! "jolt.bytes/cursor-read:failure-atomicity"
                   "failed read consumed the immutable cursor"
                   {:original original :actual (:cursor result)})))))))

(deftest composed-reads-equal-one-combined-read
  (with {:test-cases 500
         :seed 20260725
         :name "jolt.bytes/cursor-read-composition/v1"
         :database ""
         :verbosity :quiet}
    [limit (g/integer 0 256)
     octets (g/vector {:size limit} (g/octet))
     position (g/integer 0 limit)
     first-size (g/integer 0 (- limit position))
     second-size
     (g/integer 0 (- limit position first-size))]
    (let [backing (byte-array (mapv unchecked-byte octets))
          original
          (bytes/cursor (bytes/window backing 0 limit) position)
          first-result (bytes/read-window original first-size)
          second-result
          (bytes/read-window (:cursor first-result) second-size)
          combined-result
          (bytes/read-window original (+ first-size second-size))]
      (when-not (= (bytes/cursor-position (:cursor second-result))
                   (bytes/cursor-position (:cursor combined-result)))
        (fail! "jolt.bytes/cursor-read:composition-position"
               "sequential and combined reads end at different positions"
               {:position position
                :first-size first-size
                :second-size second-size}))
      (when-not
       (= (vec
           (concat
            (vec (:window first-result))
            (vec (:window second-result))))
          (vec (:window combined-result)))
        (fail! "jolt.bytes/cursor-read:split-contents"
               "split read windows do not concatenate to the combined window"
               {:position position
                :first-size first-size
                :second-size second-size})))))

(defn pending-shrink-failure-atomicity-control!
  "Deliberately model the bug `failure commits position + size`.

  Every generated case is an insufficient-input read, so shrinking preserves
  the property precondition. The minimal replay must be limit 0, position 0,
  size 1."
  []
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
      (throw
       (ex-info "buggy shrink control unexpectedly passed"
                {:hegel/origin
                 "jolt.bytes/cursor-read:shrink-control-setup"})))
    (when (:flaky? result)
      (throw
       (ex-info "buggy shrink control was flaky"
                {:hegel/origin
                 "jolt.bytes/cursor-read:shrink-control-flaky"
                 :result result})))
    (let [failure (first (:failures result))
          minimized-case (-> failure :exception ex-data :case)]
      (when-not (= {:limit 0 :position 0 :size 1} minimized-case)
        (throw
         (ex-info "buggy shrink control found a different minimum"
                  {:hegel/origin
                   "jolt.bytes/cursor-read:shrink-control-minimum"
                   :actual minimized-case}))))
    result))
