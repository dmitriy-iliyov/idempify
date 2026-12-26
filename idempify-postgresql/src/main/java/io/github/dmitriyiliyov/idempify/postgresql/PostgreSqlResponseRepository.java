package io.github.dmitriyiliyov.idempify.postgresql;

import io.github.dmitriyiliyov.idempify.core.OperationStatus;
import io.github.dmitriyiliyov.idempify.core.OperationStatusMismatchException;
import io.github.dmitriyiliyov.idempify.core.response.RawResponseContainer;
import io.github.dmitriyiliyov.idempify.core.response.ResponseRepository;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public class PostgreSqlResponseRepository implements ResponseRepository {

    private final JdbcClient jdbcClient;

    public PostgreSqlResponseRepository(JdbcClient jdbcClient) {
        this.jdbcClient = Objects.requireNonNull(jdbcClient, "jdbcClient cannot be null");
    }

    @Override
    public RawResponseContainer save(UUID idempotencyKey, String exceptionClassName, String response,
                                     Set<OperationStatus> onStatuses) {
        String sql = """
                UPDATE idempotent_operations
                SET response = :newResponse
                WHERE idempotency_key = :idempotencyKey
                    AND exception_class_name IS NOT DISTINCT FROM :exceptionClassName
                    AND status IN (:onStatuses)
                RETURNING response, fingerprint, %s
        """;
        return save(sql, idempotencyKey, exceptionClassName, response, onStatuses);
    }

    @Override
    public RawResponseContainer saveIfAbsent(UUID idempotencyKey, String exceptionClassName, String response,
                                             Set<OperationStatus> onStatuses) {
        String sql = """
                UPDATE idempotent_operations
                SET response = COALESCE(response, :newResponse)
                WHERE idempotency_key = :idempotencyKey
                    AND exception_class_name IS NOT DISTINCT FROM :exceptionClassName
                    AND status IN (:onStatuses)
                RETURNING response, fingerprint, %s
        """;
        return save(sql, idempotencyKey, exceptionClassName, response, onStatuses);
    }

    private RawResponseContainer save(String sql, UUID idempotencyKey, String exceptionClassName,
                                      String response, Set<OperationStatus> onStatuses) {
        Optional<RawResponseContainer> updated = jdbcClient
                .sql(sql.formatted(PostgreSqlRepositoryUtils.REMAINING_MILLIS_COLUMN))
                .param("newResponse", response)
                .param("idempotencyKey", idempotencyKey)
                .param("exceptionClassName", exceptionClassName)
                .param("onStatuses", onStatuses.stream().map(Enum::name).toList())
                .query((rs, rowNum) -> PostgreSqlRepositoryUtils.toRawResponseContainer(rs))
                .optional();

        if (updated.isEmpty()) {
            throw new OperationStatusMismatchException(
                    "Operation (idempotencyKey=%s) has no completed record with the outcome this response answers".formatted(idempotencyKey)
            );
        }
        return updated.get();
    }

    @Override
    public Optional<RawResponseContainer> findByIdempotencyKey(UUID idempotencyKey) {
        return jdbcClient
                .sql("""
                    SELECT response, fingerprint, %s
                    FROM idempotent_operations
                    WHERE idempotency_key = ?
                """.formatted(PostgreSqlRepositoryUtils.REMAINING_MILLIS_COLUMN))
                .params(idempotencyKey)
                .query((rs, rowNum) -> PostgreSqlRepositoryUtils.toRawResponseContainer(rs))
                .optional();
    }
}
