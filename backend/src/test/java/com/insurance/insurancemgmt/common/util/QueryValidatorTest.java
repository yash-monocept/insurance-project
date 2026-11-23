package com.insurance.insurancemgmt.common.util;

import com.insurance.insurancemgmt.common.exception.InvalidPaginationException;
import com.insurance.insurancemgmt.common.exception.InvalidSortingException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.data.domain.Sort;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * PAG-RUL-001..010, SRT-RUL-001..005, SRS 26.3 recommended values.
 */
class QueryValidatorTest {

    private static final Set<String> FIELDS = Set.of("createdDate", "name");

    @Test
    void recommendedDefaultsMatchSrs() {
        assertThat(QueryValidator.DEFAULT_PAGE).isEqualTo(1);
        assertThat(QueryValidator.DEFAULT_SIZE).isEqualTo(10);
        assertThat(QueryValidator.MAX_PAGE_SIZE).isEqualTo(100);
        assertThat(QueryValidator.DEFAULT_SORT_FIELD).isEqualTo("createdDate");
        assertThat(QueryValidator.DEFAULT_SORT_DIRECTION).isEqualTo("desc");
    }

    @ParameterizedTest
    @CsvSource({"1,1", "1,10", "5,100"})
    void acceptsValidPagination(int page, int size) {
        assertThatCode(() -> QueryValidator.validatePagination(page, size)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource({"0,10", "-1,10", "1,0", "1,-5", "1,101"})
    void rejectsInvalidPagination(int page, int size) {
        assertThatThrownBy(() -> QueryValidator.validatePagination(page, size))
                .isInstanceOf(InvalidPaginationException.class);
    }

    @Test
    void invalidPaginationMapsTo400() {
        InvalidPaginationException ex = new InvalidPaginationException("bad");
        assertThat(ex.getStatusCode()).isEqualTo(400);
        assertThat(ex.getErrorCode()).isEqualTo("INVALID_PAGINATION");
    }

    @Test
    void blankSortFieldFallsBackToCreatedDateDescending() {
        Sort sort = QueryValidator.buildSort(null, null, FIELDS);
        Sort.Order order = sort.getOrderFor("createdDate");
        assertThat(order).isNotNull();
        assertThat(order.getDirection()).isEqualTo(Sort.Direction.DESC);
    }

    @Test
    void sortDirectionIsCaseInsensitive() {
        Sort sort = QueryValidator.buildSort("name", " ASC ", FIELDS);
        assertThat(sort.getOrderFor("name").getDirection()).isEqualTo(Sort.Direction.ASC);
    }

    @Test
    void rejectsSortFieldOutsideAllowList() {
        assertThatThrownBy(() -> QueryValidator.buildSort("password", "asc", FIELDS))
                .isInstanceOf(InvalidSortingException.class)
                .hasMessageContaining("password");
    }

    @Test
    void rejectsUnknownSortDirection() {
        assertThatThrownBy(() -> QueryValidator.normalizeDirection("sideways"))
                .isInstanceOf(InvalidSortingException.class);
    }
}
