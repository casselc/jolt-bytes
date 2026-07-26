(ns jolt.spike.cursor-oracle-gate
  (:require [clojure.edn :as edn]
            [jolt.bytes.cursor-oracle :as cursor]))

(defn- fail! [message data]
  (throw (ex-info message data)))

(defn- verify-read!
  [[limit position size accepted? _ committed-position _
    remaining-after read-start read-end :as row]]
  (let [actual (cursor/read-step limit position size)
        expected-span
        (when accepted? [read-start read-end])]
    (when-not (= accepted? (:accepted? actual))
      (fail! "acceptance mismatch" {:row row :actual actual}))
    (when-not (= committed-position (:position actual))
      (fail! "position mismatch" {:row row :actual actual}))
    (when-not (= remaining-after (:remaining actual))
      (fail! "remaining mismatch" {:row row :actual actual}))
    (when-not (= expected-span (:span actual))
      (fail! "span mismatch" {:row row :actual actual}))))

(defn- verify-composition!
  [[limit position first-size second-size
    after-first after-second remaining-after :as row]]
  (let [first-result (cursor/read-step limit position first-size)
        second-result
        (cursor/read-step limit (:position first-result) second-size)
        combined-result
        (cursor/read-step limit position (+ first-size second-size))]
    (when-not (and (:accepted? first-result)
                   (:accepted? second-result)
                   (:accepted? combined-result))
      (fail! "composition row rejected" {:row row}))
    (when-not (= after-first (:position first-result))
      (fail! "first composition position mismatch"
             {:row row :actual first-result}))
    (when-not (= after-second
                 (:position second-result)
                 (:position combined-result))
      (fail! "composition final position mismatch"
             {:row row
              :sequential second-result
              :combined combined-result}))
    (when-not (= remaining-after
                 (:remaining second-result)
                 (:remaining combined-result))
      (fail! "composition remaining mismatch"
             {:row row
              :sequential second-result
              :combined combined-result}))
    (when-not (= [position after-first] (:span first-result))
      (fail! "first split span mismatch" {:row row}))
    (when-not (= [after-first after-second] (:span second-result))
      (fail! "second split span mismatch" {:row row}))
    (when-not (= [position after-second] (:span combined-result))
      (fail! "combined span mismatch" {:row row}))))

(defn- run-gate! [runtime path]
  (let [corpus (edn/read-string (slurp path))
        reads (:read-rows corpus)
        compositions (:composition-rows corpus)]
    (when-not (= (:read-count corpus) (count reads))
      (fail! "read corpus count mismatch" {:path path}))
    (when-not (= (:composition-count corpus) (count compositions))
      (fail! "composition corpus count mismatch" {:path path}))
    (doseq [row reads]
      (verify-read! row))
    (doseq [row compositions]
      (verify-composition! row))
    {:status :verified
     :runtime (keyword runtime)
     :reads (count reads)
     :compositions (count compositions)}))

(defn -main [& [runtime path]]
  (try
    (println
     (pr-str
      (run-gate!
       (or runtime "unknown")
       (or path "../resources/byte-cursor-reads-v1.edn"))))
    (flush)
    (System/exit 0)
    (catch Throwable error
      (println
       (pr-str
        {:status :failed
         :message (ex-message error)
         :data (ex-data error)}))
      (flush)
      (System/exit 1))))
