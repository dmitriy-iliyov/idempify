package io.github.dmitriyiliyov.idempify.core.response;

import java.util.Set;

/**
 * Where the response of the current call comes from, as the core tells it to the transport, which decides by it
 * whether and how the response is recorded.
 */
public enum ResponseState {

    /**
     * The call ran the operation, so its response is the original and is recorded over any other.
     */
    TRANSIENT,

    /**
     * The call was answered from the stored outcome of an earlier one. Its response is rebuilt and may be poorer
     * than the original, so it is recorded only where the record carries none.
     */
    REPLAYED,

    /**
     * The call failed and left no outcome on the record, so there is nothing for a response to belong to.
     */
    ABSENT_DUE_TO_EXCEPTION;

    /**
     * The states whose response is recorded.
     */
    public static final Set<ResponseState> FOR_RECORDING = Set.of(TRANSIENT, REPLAYED);
}
