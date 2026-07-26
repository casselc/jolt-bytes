(declare-const capacity Int)
(declare-const source_offset Int)
(declare-const source_length Int)
(declare-const target_offset Int)
(declare-const source_valid Bool)
(declare-const destination_valid Bool)
(declare-const intervals_overlap Bool)

(assert (!
  (and
   (<= 0 capacity) (<= capacity 16)
   (<= 0 source_offset)
   (<= 0 source_length)
   (<= 0 target_offset))
  :named bounded_domain))
(assert (!
  (= source_valid
     (and
      (<= source_offset capacity)
      (<= source_length (- capacity source_offset))))
  :named source_definition))
(assert (!
  (= destination_valid
     (and
      (<= target_offset capacity)
      (<= source_length (- capacity target_offset))))
  :named destination_definition))
(assert (!
  (= intervals_overlap
     (and
      (< source_offset (+ target_offset source_length))
      (< target_offset (+ source_offset source_length))))
  :named overlap_definition))

(assert (! source_valid :named require_valid_source))
(assert (! destination_valid :named require_valid_destination))
(assert (! (> source_length 0) :named require_nonempty_copy))
(assert (!
  (= (+ target_offset source_length) capacity)
  :named require_exact_tail_destination))
(assert (! intervals_overlap :named require_in_place_overlap))
(assert (!
  (not (= source_offset target_offset))
  :named require_distinct_offsets))

(check-sat)
(get-model)
