--------------------------- MODULE MCUpdateStream ---------------------------
(* Bounds UpdateStream so that TLC has a finite number of states to check. *)
EXTENDS UpdateStream

CONSTANT MaxInFlight

StreamBound == Len(stream) <= MaxInFlight
=============================================================================
