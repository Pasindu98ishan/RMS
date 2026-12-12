package com.santhula.rms.common.error;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

/** BUG-1-011: only a unique violation is a 409 DUPLICATE; a check / not-null / foreign key violation is a 500. */
class IntegrityViolationMappingTest {

    private final ProblemWriter problems = mock(ProblemWriter.class);
    private final GlobalExceptionHandler handler = new GlobalExceptionHandler(problems, List.of());

    private void handle(String sqlState) {
        handler.integrity(new DataIntegrityViolationException("x", new SQLException("constraint", sqlState)),
                new MockHttpServletRequest("POST", "/api/v1/orders"));
    }

    @Test
    void uniqueViolation_is409_DUPLICATE() {
        handle("23505");
        verify(problems).entity(eq(HttpStatus.CONFLICT), eq("DUPLICATE"), anyString(), anyString(), anyList(), anyString());
    }

    @Test
    void checkNotNullAndForeignKeyViolations_are500_INTERNAL_ERROR_neverDuplicate() {
        for (String state : List.of("23514", "23502", "23503")) {
            handle(state);
        }
        verify(problems, org.mockito.Mockito.times(3)).entity(eq(HttpStatus.INTERNAL_SERVER_ERROR), eq("INTERNAL_ERROR"), anyString(),
                anyString(), anyList(), anyString());
    }
}
