(ns jolt.bytes.core-prerequisite-runner
  "Portable controls for the generic bare-deftype behavior required by
  jolt.bytes. JVM Clojure is the semantic reference; the proposal fork must
  match it before its main package suite is an acceptance gate."
  (:require [jolt.bytes :as bytes]))

(defn- throws? [f]
  (try
    (f)
    false
    (catch Throwable _
      true)))

(defn- controls []
  (let [view (bytes/window (byte-array [1 2]))
        cursor (bytes/cursor view 1)]
    {:window-does-not-declare-ilookup
     (not (instance? clojure.lang.ILookup view))
     :window-get-does-not-expose-length
     (= :missing (get view :length :missing))
     :window-keyword-does-not-expose-backing
     (= :missing (:backing view :missing))
     :window-assoc-rejected
     (throws? #(assoc view :length 9))
     :window-conj-rejected
     (throws? #(conj view [:extra 1]))
     :window-dissoc-rejected
     (throws? #(dissoc view :length))

     :cursor-does-not-declare-ilookup
     (not (instance? clojure.lang.ILookup cursor))
     :cursor-count-rejected
     (throws? #(count cursor))
     :cursor-get-does-not-expose-position
     (= :missing (get cursor :position :missing))
     :cursor-keyword-does-not-expose-window
     (= :missing (:view cursor :missing))
     :cursor-contains-rejected
     (throws? #(contains? cursor :position))
     :cursor-find-rejected
     (throws? #(find cursor :position))
     :cursor-assoc-rejected
     (throws? #(assoc cursor :position 99))
     :cursor-conj-rejected
     (throws? #(conj cursor [:extra 1]))
     :cursor-dissoc-rejected
     (throws? #(dissoc cursor :position))}))

(defn -main [& [runtime]]
  (let [results (controls)
        failures
        (mapv first
              (filter (fn [[_ passed?]]
                        (not passed?))
                      results))
        report
        {:status (if (empty? failures) :verified :blocked)
         :runtime (keyword (or runtime "unknown"))
         :controls (count results)
         :failed failures}]
    (println (pr-str report))
    (flush)
    (System/exit (if (empty? failures) 0 1))))
