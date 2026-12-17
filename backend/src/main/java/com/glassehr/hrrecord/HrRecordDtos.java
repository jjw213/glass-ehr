package com.glassehr.hrrecord;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 가족·학력·자격 API 요청·응답 (#292). */
public final class HrRecordDtos {

    private HrRecordDtos() {
    }

    // ── 가족 ──

    public record FamilyRequest(
            @NotBlank(message = "관계 코드는 비울 수 없어요") @Size(max = 30, message = "관계 코드는 30자 이하")
            String relationCode,
            @NotBlank(message = "이름은 비울 수 없어요") @Size(max = 50, message = "이름은 50자 이하")
            String name,
            LocalDate birthDate,
            @NotNull(message = "동거 여부는 비울 수 없어요")
            Boolean live,
            @NotNull(message = "부양 여부는 비울 수 없어요")
            Boolean support,
            @Size(max = 500, message = "메모는 500자 이하")
            String note) {
    }

    public record FamilyView(long familyId, long empId, String relationCode, String relationName, String name,
            LocalDate birthDate, boolean live, boolean support, String note) {

        static FamilyView of(HrFamily f, String relationName) {
            return new FamilyView(f.getFamilyId(), f.getEmpId(), f.getRelationCode(), relationName, f.getName(),
                    f.getBirthDate(), f.isLive(), f.isSupport(), f.getNote());
        }
    }

    // ── 학력 ──

    public record EducationRequest(
            @NotBlank(message = "학교 종류 코드는 비울 수 없어요") @Size(max = 30, message = "학교 종류 코드는 30자 이하")
            String schoolTypeCode,
            @NotBlank(message = "학교명은 비울 수 없어요") @Size(max = 100, message = "학교명은 100자 이하")
            String schoolName,
            @Size(max = 100, message = "전공은 100자 이하")
            String major,
            LocalDate enterYm,
            LocalDate gradYm,
            @Size(max = 30, message = "졸업 구분 코드는 30자 이하")
            String graduateTypeCode,
            @Size(max = 500, message = "메모는 500자 이하")
            String note) {
    }

    public record EducationView(long educationId, long empId, String schoolTypeCode, String schoolTypeName,
            String schoolName, String major, LocalDate enterYm, LocalDate gradYm,
            String graduateTypeCode, String graduateTypeName, String note) {

        static EducationView of(HrEducation e, String schoolTypeName, String graduateTypeName) {
            return new EducationView(e.getEducationId(), e.getEmpId(), e.getSchoolTypeCode(), schoolTypeName,
                    e.getSchoolName(), e.getMajor(), e.getEnterYm(), e.getGradYm(),
                    e.getGraduateTypeCode(), graduateTypeName, e.getNote());
        }
    }

    // ── 자격 ──

    public record LicenseRequest(
            @NotBlank(message = "자격 종류 코드는 비울 수 없어요") @Size(max = 30, message = "자격 종류 코드는 30자 이하")
            String licenseTypeCode,
            @NotBlank(message = "자격명은 비울 수 없어요") @Size(max = 100, message = "자격명은 100자 이하")
            String licenseName,
            @Size(max = 100, message = "발급기관은 100자 이하")
            String issuer,
            LocalDate acquiredDate,
            LocalDate expiryDate,
            @Size(max = 50, message = "자격증 번호는 50자 이하")
            String licenseNo) {
    }

    public record LicenseView(long licenseId, long empId, String licenseTypeCode, String licenseTypeName,
            String licenseName, String issuer, LocalDate acquiredDate, LocalDate expiryDate,
            String licenseNo) {

        static LicenseView of(HrLicense l, String licenseTypeName) {
            return new LicenseView(l.getLicenseId(), l.getEmpId(), l.getLicenseTypeCode(), licenseTypeName,
                    l.getLicenseName(), l.getIssuer(), l.getAcquiredDate(), l.getExpiryDate(), l.getLicenseNo());
        }
    }

    // ── 만료 앞 자격 목록 (대시보드) ──

    public record ExpiringLicenseView(long licenseId, long empId, String empNo, String empName,
            String licenseTypeCode, String licenseTypeName, String licenseName,
            LocalDate expiryDate, long daysLeft) {
    }

    // ── 변경 이력 ──

    public record ChangeView(long logId, String recordKind, String changeKind, Long recordId,
            LocalDateTime changedAt, String changedBy, String detail) {

        static ChangeView of(HrRecordChangeLog log) {
            return new ChangeView(log.getLogId(), log.getRecordKind().name(), log.getChangeKind().name(),
                    log.getRecordId(), log.getChangedAt(), log.getChangedBy(), log.getDetail());
        }
    }
}