package com.curtinhonestly.backend.service;

import com.curtinhonestly.backend.repo.UnitSpecification;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** GET /units is public, so its paging and search inputs are bounded server-side. */
class UnitListingLimitsTest {

    @Test
    void pageSizeIsClampedToTheMaximum() {
        assertThat(UnitService.clampUnitPageSize(1_000_000)).isEqualTo(UnitService.MAX_UNIT_PAGE_SIZE);
        assertThat(UnitService.clampUnitPageSize(24)).isEqualTo(24);
        assertThat(UnitService.clampUnitPageSize(0)).isEqualTo(1);
        assertThat(UnitService.clampUnitPageSize(-5)).isEqualTo(1);
    }

    @Test
    void facultyHubPageSizeStillFits() {
        // faculty.component.ts asks for 2000 units in one page.
        assertThat(UnitService.clampUnitPageSize(2000)).isEqualTo(2000);
    }

    @Test
    void searchIsTrimmedAndCut() {
        assertThat(UnitService.clampSearch(null)).isNull();
        assertThat(UnitService.clampSearch("  COMP1000 ")).isEqualTo("COMP1000");
        assertThat(UnitService.clampSearch("x".repeat(5_000))).hasSize(UnitService.MAX_SEARCH_LENGTH);
    }

    @Test
    void likeWildcardsAreEscaped() {
        assertThat(UnitSpecification.escapeLike("100%")).isEqualTo("100\\%");
        assertThat(UnitSpecification.escapeLike("a_b")).isEqualTo("a\\_b");
        assertThat(UnitSpecification.escapeLike("a\\b")).isEqualTo("a\\\\b");
        assertThat(UnitSpecification.escapeLike("comp")).isEqualTo("comp");
    }
}
