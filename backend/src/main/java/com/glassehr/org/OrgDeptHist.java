package com.glassehr.org;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 부서의 시점별 속성(이름·상위부서·부서장·정렬순서). 테이블: V008__org_dept.sql.
 * 추가로만 쌓는다. 바꿀 수 있는 것은 마지막 행의 종료일(validTo)뿐이다.
 * V035(#122): DB 키는 (enter_cd, hist_id). 부서·상위부서·부서장 FK 는 같은 법인 행만 가리킨다.
 */
@Entity
@Table(name = "org_dept_hist")
public class OrgDeptHist {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "hist_id", nullable = false, updatable = false)
    private Long histId;

    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    @Column(name = "dept_id", nullable = false, updatable = false)
    private Long deptId;

    @Column(name = "valid_from", nullable = false, updatable = false)
    private LocalDate validFrom;

    @Column(name = "valid_to")
    private LocalDate validTo;

    @Column(name = "dept_name", nullable = false, updatable = false)
    private String deptName;

    @Column(name = "parent_dept_id", updatable = false)
    private Long parentDeptId;

    @Column(name = "head_emp_id", updatable = false)
    private Long headEmpId;

    @Column(name = "sort_order", nullable = false, updatable = false)
    private Integer sortOrder;

    /** 사업장(biz_site, V148). 비어 있을 수 있다. */
    @Column(name = "site_code", updatable = false)
    private String siteCode;

    /** 코스트센터(cost_center, V148). 비어 있을 수 있다. */
    @Column(name = "cost_center_code", updatable = false)
    private String costCenterCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "change_type", nullable = false, updatable = false)
    private DeptChangeType changeType;

    @Column(name = "change_reason", updatable = false)
    private String changeReason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    protected OrgDeptHist() {
    }

    OrgDeptHist(String enterCd, long deptId, LocalDate validFrom, DeptAttrs attrs, DeptChangeType changeType,
            String changeReason, LocalDateTime now) {
        this.enterCd = enterCd;
        this.deptId = deptId;
        this.validFrom = validFrom;
        this.deptName = attrs.name();
        this.parentDeptId = attrs.parentDeptId();
        this.headEmpId = attrs.headEmpId();
        this.sortOrder = attrs.sortOrder();
        this.siteCode = attrs.siteCode();
        this.costCenterCode = attrs.costCenterCode();
        this.changeType = changeType;
        this.changeReason = changeReason;
        this.createdAt = now;
    }

    /** 이 행을 {@code date}(제외)까지로 닫는다. */
    void closeAt(LocalDate date) {
        this.validTo = date;
    }

    /** 반개구간 [validFrom, validTo)에 date 가 들어가면 true. */
    boolean isEffectiveOn(LocalDate date) {
        return !validFrom.isAfter(date) && (validTo == null || date.isBefore(validTo));
    }

    DeptAttrs attrs() {
        return new DeptAttrs(deptName, parentDeptId, headEmpId, sortOrder, siteCode, costCenterCode);
    }

    public Long getHistId() {
        return histId;
    }

    public String getEnterCd() {
        return enterCd;
    }

    public Long getDeptId() {
        return deptId;
    }

    public LocalDate getValidFrom() {
        return validFrom;
    }

    public LocalDate getValidTo() {
        return validTo;
    }

    public String getDeptName() {
        return deptName;
    }

    public Long getParentDeptId() {
        return parentDeptId;
    }

    public Long getHeadEmpId() {
        return headEmpId;
    }

    public int getSortOrder() {
        return sortOrder;
    }

    public String getSiteCode() {
        return siteCode;
    }

    public String getCostCenterCode() {
        return costCenterCode;
    }

    public DeptChangeType getChangeType() {
        return changeType;
    }

    public String getChangeReason() {
        return changeReason;
    }

    /** 시점별 속성 묶음. */
    record DeptAttrs(String name, Long parentDeptId, Long headEmpId, int sortOrder, String siteCode,
            String costCenterCode) {
        /** 사업장·코스트센터 없이(V148 이전 호출). */
        DeptAttrs(String name, Long parentDeptId, Long headEmpId, int sortOrder) {
            this(name, parentDeptId, headEmpId, sortOrder, null, null);
        }

        boolean sameParent(DeptAttrs o) {
            return Objects.equals(parentDeptId, o.parentDeptId);
        }
    }
}
