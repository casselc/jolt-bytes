(ns jolt.bytes
  "Immutable, identity-semantic views over aliased byte arrays.

  Window descriptors are immutable, but their backing arrays are not. A
  retained array alias can therefore change the bytes observed by a Window.
  Cursor is a provisional immutable read position over one Window.")

(defn- fail!
  [reason message data]
  (throw
   (ex-info message
            (assoc data
                   :jolt.bytes/error reason
                   :jolt.bytes/version 1))))

(defn- require-byte-array!
  [backing]
  (when-not (bytes? backing)
    (fail! :invalid-backing
           "jolt.bytes/window requires a byte array"
           {:backing backing})))

(defn- require-integer!
  [operation argument value]
  (when-not (integer? value)
    (fail! :invalid-integer
           (str operation " requires an integer " (name argument))
           {:operation operation
            :argument argument
            :value value})))

(defn- require-window-bounds!
  [capacity start end]
  (require-integer! "jolt.bytes/window" :start start)
  (require-integer! "jolt.bytes/window" :end end)
  (when-not (and (<= 0 start) (<= start end) (<= end capacity))
    (fail! :invalid-window-bounds
           "jolt.bytes/window bounds must satisfy 0 <= start <= end <= capacity"
           {:capacity capacity
            :start start
            :end end})))

(defn- signed-byte-at
  [^bytes backing index]
  ;; Jolt stores byte-array slots as unboxed octets while the JVM exposes
  ;; byte[] slots as signed bytes. unchecked-byte makes traversal identical.
  (unchecked-byte (aget backing index)))

(defn- byte-array-length [^bytes backing]
  (alength backing))

(defn- valid-index?
  [length index]
  (and (integer? index)
       (<= 0 index)
       (< index length)))

(deftype Window [backing offset length]
  Object
  (equals [this other]
    ;; Jolt currently gives an otherwise-unadorned deftype structural `=`,
    ;; unlike the JVM. State the selected identity contract explicitly.
    (identical? this other))
  (hashCode [this]
    (System/identityHashCode this))

  clojure.lang.Seqable
  (seq [_]
    (when (pos? length)
      (map (fn [index]
             (signed-byte-at backing index))
           (range offset (+ offset length)))))

  clojure.lang.Counted
  (count [_] length)

  clojure.lang.Indexed
  (nth [_ index]
    (let [index (int index)]
      (if (valid-index? length index)
        (signed-byte-at backing (+ offset index))
        (throw
         (IndexOutOfBoundsException.
          (str "jolt.bytes/Window index out of bounds: " index))))))
  (nth [_ index not-found]
    (let [index (int index)]
      (if (valid-index? length index)
        (signed-byte-at backing (+ offset index))
        not-found)))

  clojure.lang.IReduce
  (reduce [_ f]
    (if (zero? length)
      (f)
      (loop [index 1
             acc (signed-byte-at backing offset)]
        (if (< index length)
          (let [next-acc
                (f acc (signed-byte-at backing (+ offset index)))]
            (if (reduced? next-acc)
              @next-acc
              (recur (inc index) next-acc)))
          acc))))

  clojure.lang.IReduceInit
  (reduce [_ f init]
    (loop [index 0
           acc init]
      (if (< index length)
        (let [next-acc
              (f acc (signed-byte-at backing (+ offset index)))]
          (if (reduced? next-acc)
            @next-acc
            (recur (inc index) next-acc)))
        acc))))

;; `deftype` publishes its generated ->Window Var unless told otherwise after
;; expansion. Jolt also represents the Window type token as a Var, while the JVM
;; resolves it as a Class. Keep both Jolt constructor Vars out of ns-publics
;; without trying to attach Var metadata to the JVM Class.
(alter-meta! #'->Window assoc :private true)
(let [type-token (ns-resolve 'jolt.bytes 'Window)]
  (when (var? type-token)
    (alter-meta! type-token assoc :private true)))

(defn window
  "Create a Window over all of `backing`, or over strict half-open
  `[start,end)` absolute byte-array bounds."
  ([backing]
   (require-byte-array! backing)
   (Window. backing 0 (byte-array-length backing)))
  ([backing start end]
   (require-byte-array! backing)
   (let [capacity (byte-array-length backing)]
     (require-window-bounds! capacity start end)
     (Window. backing start (- end start)))))

(defn- window-backing [^Window value]
  (.-backing value))

(defn- window-offset [^Window value]
  (.-offset value))

(defn- require-window!
  [operation value]
  (when-not (instance? Window value)
    (fail! :invalid-window
           (str operation " requires a jolt.bytes/Window")
           {:operation operation
            :value value})))

(defn- require-slice-bounds!
  [length start end]
  (require-integer! "jolt.bytes/slice" :start start)
  (require-integer! "jolt.bytes/slice" :end end)
  (when-not (and (<= 0 start) (<= start end) (<= end length))
    (fail! :invalid-slice-bounds
           "jolt.bytes/slice bounds must satisfy 0 <= start <= end <= parent length"
           {:parent-length length
            :start start
            :end end})))

(defn slice
  "Create an O(1) child Window with strict parent-relative half-open bounds.
  The child shares its parent's backing array and cannot escape the parent."
  ([value start]
   (require-window! "jolt.bytes/slice" value)
   (slice value start (count value)))
  ([value start end]
   (require-window! "jolt.bytes/slice" value)
   (let [length (count value)]
     (require-slice-bounds! length start end)
     (Window. (window-backing value)
              (+ (window-offset value) start)
              (- end start)))))

(defn copy-into!
  "Copy every byte in `source` into `target` beginning at `target-offset`.

  The destination must be a byte array and the complete copy must fit. Source
  and target may share storage; overlap has `System/arraycopy`/memmove
  semantics. Returns the mutated target without exposing the Window's backing
  array."
  ([source target]
   (copy-into! source target 0))
  ([source target target-offset]
   (require-window! "jolt.bytes/copy-into!" source)
   (when-not (bytes? target)
     (fail! :invalid-copy-target
            "jolt.bytes/copy-into! requires a byte-array target"
            {:target target}))
   (require-integer!
    "jolt.bytes/copy-into!" :target-offset target-offset)
   (let [source-length (count source)
         target-capacity (byte-array-length target)]
     ;; Compare the length with remaining capacity before adding it, so a
     ;; fixed-width runtime cannot turn an oversized offset into false success.
     (when-not (and (<= 0 target-offset)
                    (<= target-offset target-capacity)
                    (<= source-length
                        (- target-capacity target-offset)))
       (fail! :invalid-copy-bounds
              "jolt.bytes/copy-into! source must fit in the target"
              {:source-length source-length
               :target-capacity target-capacity
               :target-offset target-offset}))
     (System/arraycopy
      (window-backing source)
      (window-offset source)
      target
      target-offset
      source-length)
     target)))

(deftype Cursor [view position]
  Object
  (equals [this other]
    ;; Cursor has no selected value-equality contract. Preserve the JVM
    ;; deftype default explicitly so Jolt does not expose structural equality.
    (identical? this other))
  (hashCode [this]
    (System/identityHashCode this)))

;; As with Window, these Jolt constructor Vars can create an invalid position
;; and are representation machinery rather than part of the Clojure API.
(alter-meta! #'->Cursor assoc :private true)
(let [type-token (ns-resolve 'jolt.bytes 'Cursor)]
  (when (var? type-token)
    (alter-meta! type-token assoc :private true)))

(defn cursor
  "Create an immutable Cursor at position zero, or at an explicit position
  satisfying `0 <= position <= count(window)`."
  ([value]
   (cursor value 0))
  ([value position]
   (require-window! "jolt.bytes/cursor" value)
   (require-integer! "jolt.bytes/cursor" :position position)
   (when-not (and (<= 0 position) (<= position (count value)))
     (fail! :invalid-cursor-position
            "jolt.bytes/cursor position must be within its Window"
            {:position position
             :window-length (count value)}))
   (Cursor. value position)))

(defn- require-cursor!
  [operation value]
  (when-not (instance? Cursor value)
    (fail! :invalid-cursor
           (str operation " requires a jolt.bytes/Cursor")
           {:operation operation
            :value value})))

(defn cursor-window
  "Return the immutable Window traversed by a Cursor.

  This exposes the validated view, not its backing array. Consumers that scan
  several bytes can therefore keep a local numeric index and construct one
  committed Cursor at the end instead of allocating a read result per byte."
  [value]
  (require-cursor! "jolt.bytes/cursor-window" value)
  (.-view ^Cursor value))

(defn cursor-position
  "Return a Cursor's immutable position."
  [value]
  (require-cursor! "jolt.bytes/cursor-position" value)
  (.-position ^Cursor value))

(defn remaining
  "Return the number of bytes remaining in a Cursor's Window."
  [value]
  (require-cursor! "jolt.bytes/remaining" value)
  (- (count (cursor-window value))
     (.-position ^Cursor value)))

(defn read-window
  "Transactionally read `size` bytes from an immutable Cursor.

  Success returns `{:status :ok :window child :cursor next}`. Insufficient
  input returns `{:status :insufficient-input :window nil :cursor original}`.
  Acceptance compares `size` to remaining before adding it to the position, so
  a fixed-width runtime cannot turn an oversized request into a false success."
  [value size]
  (require-cursor! "jolt.bytes/read-window" value)
  (require-integer! "jolt.bytes/read-window" :size size)
  (when (neg? size)
    (fail! :invalid-read-size
           "jolt.bytes/read-window size must be non-negative"
           {:size size}))
  (let [view (cursor-window value)
        position (.-position ^Cursor value)
        available (- (count view) position)]
    (if (<= size available)
      (let [next-position (+ position size)]
        {:status :ok
         :window (slice view position next-position)
         :cursor (Cursor. view next-position)})
      {:status :insufficient-input
       :window nil
       :cursor value})))
