package com.curtinhonestly.backend.domain;


import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;
import org.hibernate.annotations.UuidGenerator;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

@Entity

// Map to the "reviews" table
@Table(
        name = "reviews",
        uniqueConstraints = @UniqueConstraint(name = "uk_reviews_user_unit", columnNames = {"user_id", "unit_id"})
)

// Lombok getters/setters
@Getter
@Setter

// Lombok constructors
@NoArgsConstructor
@AllArgsConstructor

// Json setup
@JsonInclude(JsonInclude.Include.NON_DEFAULT)

// Review class - Holds data for CurtinHonestly reviews.
public class Review {
    @Id
    @UuidGenerator
    private String id;

    private int rating; // 1-5
    private Integer finalGrade; // Optional
    @Column(length = 2000)
    private String reviewText;
    /**
     * TRANSITIONAL - superseded by termType/termYear, no longer read by anything.
     *
     * Kept populated with a canonical label for one release so a rollback does not
     * lose term data written in the meantime, and so the column can be dropped in a
     * later migration rather than in the same deploy that stops using it.
     */
    private String semesterTaken;

    /** Which teaching period. Null when the student did not answer. */
    @Enumerated(EnumType.STRING)
    @Column(name = "term_type")
    private AcademicTerm termType;

    /**
     * Year the term belongs to. Null when unanswered or when termType is
     * EARLIER_UNSPECIFIED. For SUMMER this is the year the term *ends* in.
     */
    @Column(name = "term_year")
    private Integer termYear;

    private String professor; // Optional

    private int workload; // 0-10
    private boolean hasExam; // Optional
    private boolean wouldTakeAgain;

    // Denormalized count of rows in review_likes for this review. Kept in sync by ReviewLikeService.
    // The DB-level DEFAULT is required, not cosmetic: ddl-auto=update adds this column to an
    // already-populated reviews table, and Postgres rejects ADD COLUMN ... NOT NULL without a
    // default. Hibernate logs that failure and boots anyway, so the column silently never gets
    // created and every SELECT on reviews then fails. Same convention as e4ee43d.
    //
    // updatable = false: the count only ever changes through the atomic UPDATEs in
    // ReviewRepo (incrementLikeCount / decrementLikeCount). Writing it back from an
    // entity (a like, or an unrelated review edit) used read-modify-write, so
    // concurrent likes overwrote each other and lost increments.
    @Column(nullable = false, updatable = false, columnDefinition = "INTEGER DEFAULT 0 NOT NULL")
    private int likeCount = 0;

    // Predefined assessment/experience tags (review-experience.md #4) — a
    // fixed enum set, mirroring User.roles' @ElementCollection pattern.
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "review_tags", joinColumns = @JoinColumn(name = "review_id"))
    @Enumerated(EnumType.STRING)
    @Column(name = "tag", nullable = false)
    private Set<ReviewTag> tags = new HashSet<>();

    @Column(nullable = false, updatable = false, columnDefinition = "TIMESTAMPTZ DEFAULT NOW() NOT NULL")
    private Instant createdAt = Instant.now();

    @ManyToOne
    @JoinColumn(name = "unit_id", nullable = false)
    private Unit unit;

    // Nullable: account deletion anonymizes reviews (detaches the author) by
    // default rather than deleting them — the review content is the site's
    // asset, not the identity. @OnDelete mirrors that at the DB level too, so
    // even a row deleted outside the app doesn't orphan-delete its reviews.
    @ManyToOne
    @JoinColumn(name = "user_id")
    @OnDelete(action = OnDeleteAction.SET_NULL)
    @JsonIgnore
    private User user;

}

