package com.scigraphrag.core.modules.billing.entity;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MapsId;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "plan_features")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
public class PlanFeatureEntity {
    @EmbeddedId private PlanFeatureId id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @MapsId("featureId")
    @JoinColumn(name = "feature_id", nullable = false)
    private EntitlementFeatureEntity feature;

    @Column(nullable = false)
    private boolean enabled;

    @Column(precision = 19, scale = 4)
    private BigDecimal quota;

    @Column(name = "unit_cost", precision = 19, scale = 4)
    private BigDecimal unitCost;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "cost_rule_json", columnDefinition = "jsonb")
    private JsonNode costRule;
}
