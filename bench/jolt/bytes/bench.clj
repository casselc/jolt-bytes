(ns jolt.bytes.bench
  (:require [jolt.bytes :as bytes]))

(defn- run-iterations [iterations f]
  (loop [index 0
         checksum 0]
    (if (< index iterations)
      (recur (inc index) (+ checksum (f index)))
      checksum)))

(defn- measure
  [name iterations represented-bytes f]
  (run-iterations (min iterations 10000) f)
  (let [started (System/nanoTime)
        checksum (run-iterations iterations f)
        elapsed (- (System/nanoTime) started)]
    {:name name
     :iterations iterations
     :represented-bytes represented-bytes
     :elapsed-ns elapsed
     :ns-per-operation
     (/ (double elapsed) (double iterations))
     :checksum checksum}))

(defn- explicit-read-position [limit position size]
  (let [available (- limit position)]
    (if (<= size available)
      (+ position size)
      position)))

(defn- run-benchmarks [runtime]
  (let [capacity 4096
        backing
        (byte-array
         (map (fn [index]
                (unchecked-byte (mod index 256)))
              (range capacity)))
        view (bytes/window backing)
        cursor (bytes/cursor view)]
    {:runtime (keyword runtime)
     :capacity capacity
     :measurements
     [(measure :direct-array-index
               500000
               1
               (fn [index]
                 (unchecked-byte
                  (aget backing (mod index capacity)))))
      (measure :window-index
               500000
               1
               (fn [index]
                 (nth view (mod index capacity))))
      (measure :window-reduce
               1000
               capacity
               (fn [_]
                 (reduce + 0 view)))
      (measure :slice-one-byte
               200000
               1
               (fn [index]
                 (count
                  (bytes/slice
                   view
                   (mod index capacity)
                   (inc (mod index capacity))))))
      (measure :slice-full-window
               200000
               capacity
               (fn [_]
                 (count (bytes/slice view 0 capacity))))
      (measure :cursor-read-one-byte
               200000
               1
               (fn [_]
                 (bytes/cursor-position
                  (:cursor (bytes/read-window cursor 1)))))
      (measure :cursor-read-full-window
               200000
               capacity
               (fn [_]
                 (bytes/cursor-position
                  (:cursor
                   (bytes/read-window cursor capacity)))))
      (measure :explicit-offset-read-one-byte
               200000
               1
               (fn [_]
                 (explicit-read-position capacity 0 1)))
      (measure :explicit-offset-read-full-window
               200000
               capacity
               (fn [_]
                 (explicit-read-position capacity 0 capacity)))]}))

(defn -main [& [runtime]]
  (try
    (println (pr-str (run-benchmarks (or runtime "unknown"))))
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
