(ns jolt.bytes.cursor-oracle
  "Independent portable reference for the bounded Cursor oracle.

  This namespace is hand-written Clojure and is not emitted by Ansatz. Its
  inputs are mathematical naturals with `position <= limit`; invalid machine
  values are deliberately outside this model.")

(defn- natural? [value]
  (and (integer? value) (not (neg? value))))

(defn read-step
  "Model one immutable read.

  Success returns the exact half-open span and a new position. Insufficient
  input returns no span and preserves both position and remaining bytes."
  [limit position size]
  (when-not (and (natural? limit)
                 (natural? position)
                 (natural? size)
                 (<= position limit))
    (throw
     (ex-info "cursor input is outside the natural-number model"
              {:limit limit :position position :size size})))
  ;; Comparing against remaining avoids depending on machine addition in the
  ;; acceptance decision. The Ansatz definition independently uses
  ;; `position + size <= limit`; the bounded differential checks equivalence.
  (let [remaining (- limit position)
        accepted? (<= size remaining)]
    (if accepted?
      (let [next-position (+ position size)]
        {:accepted? true
         :position next-position
         :remaining (- remaining size)
         :span [position next-position]})
      {:accepted? false
       :position position
       :remaining remaining
       :span nil})))
