(set-option :produce-unsat-cores true)

(declare-const source_capacity Int)
(declare-const source_offset Int)
(declare-const source_length Int)
(declare-const target_capacity Int)
(declare-const target_offset Int)
(declare-const source_valid Bool)
(declare-const destination_valid Bool)
(declare-const implementation_allow Bool)
(declare-const range_escape Bool)
(declare-const violation Bool)

(assert (!
  (and
   (<= 0 source_capacity) (<= source_capacity 16)
   (<= 0 target_capacity) (<= target_capacity 16))
  :named capacity_domain))
(assert (!
  (and
   (<= 0 source_offset) (<= source_offset 16)
   (<= 0 source_length) (<= source_length 16)
   (<= 0 target_offset) (<= target_offset 16))
  :named range_domain))

(assert (!
  (= source_valid
     (and
      (<= source_offset source_capacity)
      (<= source_length (- source_capacity source_offset))))
  :named source_window_definition))
(assert (! source_valid :named validated_source_window))
(assert (!
  (= destination_valid
     (and
      (<= target_offset target_capacity)
      (<= source_length (- target_capacity target_offset))))
  :named destination_definition))
(assert (!
  (= implementation_allow (and source_valid destination_valid))
  :named evaluator_definition))
(assert (!
  (= range_escape
     (or
      (> (+ source_offset source_length) source_capacity)
      (> (+ target_offset source_length) target_capacity)))
  :named escape_definition))
(assert (!
  (= violation (and implementation_allow range_escape))
  :named violation_definition))
(assert (! violation :named violation_query))

(check-sat)
(get-unsat-core)
