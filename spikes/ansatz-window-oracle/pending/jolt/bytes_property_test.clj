(ns jolt.bytes-property-test
  "PENDING: this file is intentionally outside every classpath.

  It records the supported jolt-hegel property shape and shrink-valid control
  selected by RFD 0001. Move it into the real Window test suite only after
  `jolt.bytes/Window` exists and the jolt-hegel dependency is pinned."
  (:require [clojure.test :refer [deftest]]
            [hegel.clojure-test :refer [with]]
            [hegel.core :as h]
            [hegel.generator :as g]
            [jolt.bytes :as bytes]))

(defn- signed-octet [octet]
  (if (> octet 127) (- octet 256) octet))

(defn- fail! [origin message data]
  (throw (ex-info message (assoc data :hegel/origin origin))))

(deftest valid-window-slices-follow-proved-geometry
  (with {:test-cases 500
         :seed 20260724
         :name "jolt.bytes/window-slice-containment/v1"
         :database ""
         :verbosity :quiet
         :report-multiple-failures? true}
    [capacity (g/integer 0 256)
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
                (subvec octets (+ offset start) (+ offset end)))]
      (h/fprn :case {:capacity capacity
                     :offset offset
                     :length length
                     :start start
                     :end end})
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
      ;; Aliasing is deliberately a runtime-only obligation.
      (when (pos? (count child))
        (let [replacement (if (zero? (nth child 0)) 1 0)]
          (aset-byte backing (+ offset start) replacement)
          (when-not (= replacement (nth child 0))
            (fail! "jolt.bytes/window-slice:backing-alias"
                   "slice does not observe its shared backing"
                   {:replacement replacement})))))))

(defn pending-shrink-valid-control!
  "Deliberately exercise the buggy `child length = end` construction.

  Every generated input satisfies the positive-domain hypotheses and every
  generated input makes the buggy child escape. Once enabled, the minimized
  replay must be the empty-tail witness and must not be flaky."
  []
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
      (throw (ex-info "buggy shrink control unexpectedly passed"
                      {:hegel/origin
                       "jolt.bytes/window-slice:shrink-control-setup"})))
    (when (:flaky? result)
      (throw (ex-info "buggy shrink control was flaky"
                      {:hegel/origin
                       "jolt.bytes/window-slice:shrink-control-flaky"
                       :result result})))
    (let [failure (first (:failures result))
          minimized-case
          (-> failure :exception ex-data :case)]
      (when-not (= {:capacity 1
                    :offset 0
                    :length 1
                    :start 1
                    :end 1}
                   minimized-case)
        (throw (ex-info "buggy shrink control found a different minimum"
                        {:hegel/origin
                         "jolt.bytes/window-slice:shrink-control-minimum"
                         :actual minimized-case}))))
    result))
