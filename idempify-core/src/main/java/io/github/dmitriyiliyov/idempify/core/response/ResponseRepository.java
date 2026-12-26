package io.github.dmitriyiliyov.idempify.core.response;

import io.github.dmitriyiliyov.idempify.core.OperationStatus;
import io.github.dmitriyiliyov.idempify.core.OperationStatusMismatchException;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The response a completed operation answered with, read and written where it lives - on the operation's own
 * record.
 * <p>
 * This is not a store of its own: an implementation writes onto the row the operation already occupies and
 * reads back from that same row, so there is no second copy to go stale. It carries the replayable part
 * alone - the response, the fingerprint to check it against, and the time the record has left - which is what
 * lets a repeat be answered without decoding a result nobody asked for.
 * <p>
 * This is also the seam a cache decorates: a lookup here is what an entry kept in front of the store stands
 * in for, and a miss falls through to the row.
 */
public interface ResponseRepository {

    /**
     * Writes the response onto the record of the operation already claimed under this key, and hands back the
     * record as it now stands. A response already there is replaced: this one comes from the call that ran the
     * operation, and outranks one a repeat has put there meanwhile through {@link #saveIfAbsent}.
     * <p>
     * The write is conditional on the record standing in one of {@code onStatuses}: a record still running, or one
     * already reclaimed by a later attempt, is not this response's own, and attaching the answer to it would let
     * one operation reply with another's. It is conditional on the outcome as well: the failure the response
     * answers has to be the one the record keeps, by class name, so the answer to a failure that came after the
     * operation never stands for its result. A missed condition is a failure rather than an outcome to inspect, as
     * everywhere else in this store, and leaves the record as it was.
     *
     * @param idempotencyKey     the key the operation was claimed under.
     * @param exceptionClassName the class name of the failure the response answers, {@code null} when it answers a
     *                           result; {@code null} matches only a record that keeps no failure.
     * @param response           the answer to replay.
     * @param onStatuses         the statuses the record may stand in to take the response.
     * @return the record as it now stands - the response just written, the fingerprint it was claimed with,
     *         and how long it may still be replayed.
     * @throws OperationStatusMismatchException if no record under the key meets the condition.
     */
    RawResponseContainer save(UUID idempotencyKey, String exceptionClassName, String response,
                              Set<OperationStatus> onStatuses);

    /**
     * Writes the response of a repeat onto a record that carries none, and leaves one that does as it is. Such a
     * response is rebuilt from the stored outcome, so it may lack what the business method put on its response
     * itself, a header for instance, and must never displace the original.
     * <p>
     * The check and the write are one atomic step. The condition on the record is the one of {@link #save}, and
     * missing it is a failure in the same way; a response already present is not a miss. Neither the expiry nor
     * the fingerprint of the record changes.
     *
     * @param idempotencyKey     the key the operation was claimed under.
     * @param exceptionClassName the class name of the failure the response answers, {@code null} when it answers a
     *                           result; {@code null} matches only a record that keeps no failure.
     * @param response           the answer to replay if the record has none.
     * @param onStatuses         the statuses the record may stand in to take the response.
     * @return the record as it now stands, carrying the response that was there before this call if there was one,
     *         and not necessarily the one passed in.
     * @throws OperationStatusMismatchException if no record under the key meets the condition.
     */
    RawResponseContainer saveIfAbsent(UUID idempotencyKey, String exceptionClassName, String response,
                                      Set<OperationStatus> onStatuses);

    /**
     * Reads the record without claiming it.
     *
     * @param idempotencyKey the key the operation was claimed under.
     * @return the record, or empty if the key was never claimed. A record that was claimed and has no response yet is
     *         present, with a {@code null} {@link RawResponseContainer#getResponse()}.
     */
    Optional<RawResponseContainer> findByIdempotencyKey(UUID idempotencyKey);
}
