---------------------------- MODULE UpdateStream ----------------------------
(***************************************************************************)
(* A backend cache publishes each change onto an ordered, lossless stream, *)
(* and one subscriber applies those changes to its own copy.               *)
(*                                                                         *)
(* This is a starter example, not a model of the real subscription         *)
(* protocol: there are no snapshots, patches, disconnects or cache         *)
(* deletion.                                                               *)
(***************************************************************************)
EXTENDS Naturals, Sequences

CONSTANTS
    Keys,
    Values,
    NoValue     \* Marks a key with no entry

ASSUME NoValue \notin Values

VARIABLES
    backend,    \* The backend's entries
    stream,     \* Updates published but not yet applied, oldest first
    view        \* The subscriber's copy of the entries

vars == <<backend, stream, view>>

Entries == [Keys -> Values \cup {NoValue}]
Updates == [key : Keys, value : Values \cup {NoValue}]

TypeOK ==
    /\ backend \in Entries
    /\ stream \in Seq(Updates)
    /\ view \in Entries

Init ==
    /\ backend = [k \in Keys |-> NoValue]
    /\ stream = <<>>
    /\ view = backend

Publish(k, v) ==
    /\ backend' = [backend EXCEPT ![k] = v]
    /\ stream' = Append(stream, [key |-> k, value |-> v])
    /\ UNCHANGED view

Put(k, v) == Publish(k, v)

Remove(k) ==
    /\ backend[k] # NoValue
    /\ Publish(k, NoValue)

Deliver ==
    /\ stream # <<>>
    /\ view' = [view EXCEPT ![Head(stream).key] = Head(stream).value]
    /\ stream' = Tail(stream)
    /\ UNCHANGED backend

Next ==
    \/ \E k \in Keys, v \in Values : Put(k, v)
    \/ \E k \in Keys : Remove(k)
    \/ Deliver

Spec == Init /\ [][Next]_vars

-----------------------------------------------------------------------------

RECURSIVE Replay(_, _)
Replay(entries, updates) ==
    IF updates = <<>>
    THEN entries
    ELSE Replay([entries EXCEPT ![Head(updates).key] = Head(updates).value],
                Tail(updates))

\* Applying everything still in flight brings the subscriber level with the
\* backend. With nothing in flight, the two are equal.
ViewCatchesUp == Replay(view, stream) = backend
=============================================================================
