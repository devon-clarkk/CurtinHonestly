package com.curtinhonestly.backend.service;

import com.curtinhonestly.backend.domain.CoursePrerequisiteOption;
import com.curtinhonestly.backend.domain.Faculty;
import com.curtinhonestly.backend.domain.Unit;
import com.curtinhonestly.backend.domain.UnitLevel;
import com.curtinhonestly.backend.domain.UnitPrerequisiteGroup;
import com.curtinhonestly.backend.domain.UnitPrerequisiteOption;
import com.curtinhonestly.backend.domain.UnitTuitionPattern;
import com.curtinhonestly.backend.dto.UnitCreateRequest;
import com.curtinhonestly.backend.dto.UnitDetailsDTO;
import com.curtinhonestly.backend.dto.UnitSummaryDTO;
import com.curtinhonestly.backend.mapper.UnitMapper;
import com.curtinhonestly.backend.repo.UnitRepo;
import com.curtinhonestly.backend.repo.UnitSpecification;
import com.curtinhonestly.backend.util.ReviewerRank;
import org.springframework.transaction.annotation.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@Slf4j
@Transactional(rollbackFor = Exception.class)
@RequiredArgsConstructor
public class UnitService {

    private final UnitRepo unitRepo;
    private final ReviewerRankService reviewerRankService;

    /**
     * Final tiebreak on every sort. Without one, rows that compare equal have no
     * guaranteed order in Postgres, and a paginated list can repeat or skip units
     * between pages. That matters most for the default: with no reviews on a unit
     * the relevance score is exactly 0, so today every unit ties and this tiebreak
     * decides the entire ordering.
     */
    private static final Sort.Order CODE_TIEBREAK = Sort.Order.asc("code");

    @Transactional(readOnly = true)
    public Page<UnitSummaryDTO> getAllUnits(int page, int size, String search, List<Faculty> faculties, UnitLevel level, String sortBy) {
        Sort sort = sortFor(sortBy);

        Specification<Unit> spec = UnitSpecification.filterUnits(clampSearch(search), faculties, level);
        Page<Unit> units = unitRepo.findAll(spec,
                PageRequest.of(Math.max(0, page), clampUnitPageSize(size), sort));
        return units.map(UnitMapper::toSummaryDTO);
    }

    /**
     * Largest page GET /units will serve. The endpoint is public, so an unbounded
     * size let one request load and map the whole catalogue (and repeat it).
     * 2000 rather than something smaller because the faculty hub page asks for
     * every unit of one faculty in a single page (FACULTY_PAGE_SIZE in
     * faculty.component.ts); the build-time unit fetch pages at 500.
     */
    static final int MAX_UNIT_PAGE_SIZE = 2000;

    /** Longest search string GET /units will match on; longer input is cut. */
    static final int MAX_SEARCH_LENGTH = 100;

    static int clampUnitPageSize(int size) {
        return Math.min(Math.max(1, size), MAX_UNIT_PAGE_SIZE);
    }

    static String clampSearch(String search) {
        if (search == null) {
            return null;
        }
        String trimmed = search.strip();
        return trimmed.length() > MAX_SEARCH_LENGTH ? trimmed.substring(0, MAX_SEARCH_LENGTH) : trimmed;
    }

    /**
     * Maps the sortBy query parameter to an ordering, always ending in the code
     * tiebreak so pagination is stable.
     *
     * Unknown or absent values fall back to relevance rather than erroring: this
     * is a public read endpoint and a bad sort parameter should not fail a page
     * load. Relevance degrades to plain code order when nothing has reviews yet,
     * so the fallback is never worse than the old default.
     */
    private Sort sortFor(String sortBy) {
        String key = sortBy == null ? "" : sortBy.trim();

        return switch (key) {
            case "code" -> Sort.by(Sort.Order.asc("code"));
            case "code_desc" -> Sort.by(Sort.Order.desc("code"));
            case "name" -> Sort.by(Sort.Order.asc("name"), CODE_TIEBREAK);
            case "name_desc" -> Sort.by(Sort.Order.desc("name"), CODE_TIEBREAK);
            case "most_reviewed" -> Sort.by(Sort.Order.desc("reviewCount"), CODE_TIEBREAK);
            case "least_reviewed" -> Sort.by(Sort.Order.asc("reviewCount"), CODE_TIEBREAK);
            case "highest_rated" -> Sort.by(Sort.Order.desc("averageRating"), CODE_TIEBREAK);
            case "lowest_rated" -> Sort.by(Sort.Order.asc("averageRating"), CODE_TIEBREAK);
            case "highest_mark" -> Sort.by(Sort.Order.desc("averageFinalGrade"), CODE_TIEBREAK);
            case "lowest_mark" -> Sort.by(Sort.Order.asc("averageFinalGrade"), CODE_TIEBREAK);
            case "lowest_workload" -> Sort.by(Sort.Order.asc("averageWorkload"), CODE_TIEBREAK);
            case "highest_workload" -> Sort.by(Sort.Order.desc("averageWorkload"), CODE_TIEBREAK);
            default -> Sort.by(Sort.Order.desc("relevanceScore"), CODE_TIEBREAK);
        };
    }

    public Unit getUnitById(String id) throws RuntimeException
    {
        return unitRepo.findById(id).orElseThrow(() -> new RuntimeException("Unit not found"));
    }
    public UnitDetailsDTO getUnitDetailsDTOByCode(String code) throws RuntimeException {
        Unit unit = unitRepo.findByCode(code)
                .orElseThrow(() -> new RuntimeException("Unit not found"));

        // One aggregate query for every author on the page, then each card is
        // stamped with its author's tier while the reviews are mapped.
        Map<String, ReviewerRank> ranks = reviewerRankService.ranksForAuthorsOf(unit.getReviews());
        return UnitMapper.toDetailsDTO(unit, ranks);
    }
    public Unit getUnitByCode(String code) throws RuntimeException
    {
        return unitRepo.findByCode(code).orElseThrow(() -> new RuntimeException("Unit not found with code: " + code));
    }
    public Unit createUnit(UnitCreateRequest request)
    {
        try {
            log.info("Attempting to add/update unit: {}", request.code());

            Unit unit = new Unit();
            unit.setCode(request.code());
            unit.setName(request.name());
            unit.setDescription(request.description());
            unit.setUnitLink(request.unitLink());
            unit.setFaculty(request.faculty());
            unit.setLevel(request.level());
            unit.setArea(request.area());
            unit.setFieldOfEducation(request.fieldOfEducation());
            unit.setCredits(request.credits());
            unit.setContactHours(request.contactHours());
            unit.setResultType(request.resultType());

            // Check if unit with same code already exists to avoid unique constraint violations
            unitRepo.findByCode(unit.getCode()).ifPresent(existing -> {
                log.info("Unit with code {} already exists. Updating existing unit with ID: {}", unit.getCode(), existing.getId());
                unit.setId(existing.getId());
            });

            if (request.tuitionPatterns() != null) {
                unit.setTuitionPatterns(request.tuitionPatterns().stream().map(tp -> {
                    UnitTuitionPattern pattern = new UnitTuitionPattern();
                    pattern.setType(tp.type());
                    pattern.setDuration(tp.duration());
                    pattern.setUnit(unit);
                    return pattern;
                }).collect(Collectors.toList()));
            }

            if (request.prerequisiteGroups() != null) {
                unit.setPrerequisiteGroups(request.prerequisiteGroups().stream().map(g -> {
                    UnitPrerequisiteGroup group = new UnitPrerequisiteGroup();
                    group.setGroupName(g.groupName());
                    group.setRequirement(g.requirement());
                    group.setPosition(g.position());
                    group.setUnit(unit);
                    if (g.options() != null) {
                        group.setOptions(g.options().stream().map(o -> {
                            UnitPrerequisiteOption option = new UnitPrerequisiteOption();
                            option.setCode(o.code());
                            option.setTitle(o.title());
                            option.setConcurrent(o.concurrent());
                            option.setGroup(group);
                            return option;
                        }).collect(Collectors.toList()));
                    }
                    if (g.courseOptions() != null) {
                        group.setCourseOptions(g.courseOptions().stream().map(o -> {
                            CoursePrerequisiteOption option = new CoursePrerequisiteOption();
                            option.setCourseCode(o.courseCode());
                            option.setCredits(o.credits());
                            option.setTitle(o.title());
                            option.setConcurrent(o.concurrent());
                            option.setGroup(group);
                            return option;
                        }).collect(Collectors.toList()));
                    }
                    return group;
                }).collect(Collectors.toList()));
            }

            Unit savedUnit = unitRepo.save(unit);
            log.info("Successfully saved unit: {} with ID: {}", savedUnit.getCode(), savedUnit.getId());
            return savedUnit;
        } catch (Exception e) {
            log.error("Failed to create unit {}: {}", request.code(), e.getMessage(), e);
            throw e;
        }
    }
    public void deleteUnit(Unit unit)
    {
        log.info("Unit deleted");
        unitRepo.delete(unit);
    }
    public void deleteUnitById(String id) {
        Unit unit = getUnitById(id);
        deleteUnit(unit);
    }
}
