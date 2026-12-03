/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.rocketmq.studio.cluster.k8s;

import org.apache.rocketmq.studio.common.domain.enums.CertStatus;
import org.apache.rocketmq.studio.common.domain.enums.CertType;
import org.apache.rocketmq.studio.common.exception.BusinessException;
import org.apache.rocketmq.studio.common.util.TextBounds;
import org.apache.rocketmq.studio.audit.OperationAuditService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateFactory;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@Service
public class K8sCertService {
    /** `issuer VARCHAR(256)`; the other identity fields are VARCHAR(128). */
    private static final int ISSUER_MAX_LENGTH = 256;
    private static final String TRUNCATION_MARKER = "...";
    private static final int IDENTITY_MAX_LENGTH = 128;


    private static final int EXPIRING_THRESHOLD_DAYS = 30;

    private final K8sCertRepository k8sCertRepository;
    private final OperationAuditService operationAuditService;
    private final Clock clock;

    @Autowired
    public K8sCertService(K8sCertRepository k8sCertRepository, OperationAuditService operationAuditService) {
        this(k8sCertRepository, operationAuditService, Clock.systemUTC());
    }

    K8sCertService(K8sCertRepository k8sCertRepository, OperationAuditService operationAuditService, Clock clock) {
        this.k8sCertRepository = k8sCertRepository;
        this.operationAuditService = operationAuditService;
        this.clock = clock;
    }

    public List<K8sCertVO> listCerts() {
        log.info("Listing all K8s certificates");
        LocalDateTime now = LocalDateTime.now(clock);
        return k8sCertRepository.findAll().stream()
                .map(cert -> refreshExpirationState(cert, now))
                .collect(Collectors.toCollection(ArrayList::new));
    }

    public K8sCertVO createCert(CreateCertDTO command) {
        requireCommand(command);
        if (command.getType() == null) {
            throw new BusinessException(400, "type is required");
        }
        CertType type = parseCertType(command.getType());
        log.info("Creating K8s certificate: {}", command.getK8sId());

        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime notBefore = now;
        LocalDateTime notAfter = now.plusYears(1);
        // The identity fields follow the same rules as updateCert: surrounding whitespace is trimmed
        // and a blank value is rejected, so a certificate cannot be created in a state that the
        // update API (and every later lookup by identity) refuses to produce.
        String k8sId = normalizeOptionalIdentity(command.getK8sId(), "k8sId");
        String cluster = normalizeOptionalIdentity(command.getCluster(), "cluster");
        boolean certificateSupplied = command.getCertPem() != null && !command.getCertPem().isBlank();
        // A supplied certificate always wins over the submitted issuer, so only a create without one
        // validates the caller-provided value.
        String issuer = certificateSupplied ? null : normalizeOptionalIdentity(command.getIssuer(), "issuer");
        List<String> san = command.getSan();
        if (certificateSupplied) {
            X509Certificate parsed = parseCertificate(command.getCertPem());
            // Serialize certificate instants as UTC wall time: the frontend
            // (formatUtcDateTime) interprets the zoneless wire value as UTC and
            // renders it in the viewer's zone, matching every other date API.
            notBefore = LocalDateTime.ofInstant(parsed.getNotBefore().toInstant(), ZoneOffset.UTC);
            notAfter = LocalDateTime.ofInstant(parsed.getNotAfter().toInstant(), ZoneOffset.UTC);
            // The DN is derived from the uploaded PEM, so the caller cannot shorten it: bound it to
            // the column (marker included) instead of failing the whole registration - issuer is
            // informational, and an enterprise CA DN can exceed 256 characters.
            issuer = boundedIssuer(parsed.getIssuerX500Principal().getName());
            san = extractSubjectAlternativeNames(parsed);
        }

        K8sCertVO cert = K8sCertVO.builder()
                .k8sId(k8sId)
                .cluster(cluster)
                .type(type)
                .issuer(issuer)
                .notBefore(notBefore)
                .notAfter(notAfter)
                .status(CertStatus.valid)
                .san(san)
                .certPem(command.getCertPem())
                .keyPem(command.getKeyPem())
                .build();
        cert.setGmtCreate(now);
        cert.setGmtModified(now);

        K8sCertVO saved = k8sCertRepository.save(refreshExpirationState(cert, now));
        auditCertificate("CREATE_K8S_CERTIFICATE", saved);
        log.info("K8s certificate created: {} (id={})", saved.getK8sId(), saved.getId());
        return saved;
    }

    public K8sCertVO updateCert(UpdateCertDTO command) {
        requireCommand(command);
        CertType type = command.getType() == null ? null : parseCertType(command.getType());
        log.info("Updating K8s certificate: {}", command.getId());
        K8sCertVO existing = k8sCertRepository.findById(command.getId())
                .orElseThrow(() -> new BusinessException(404, "Certificate not found: " + command.getId()));

        K8sCertVO updated = copyOf(existing);
        String k8sId = normalizeOptionalIdentity(command.getK8sId(), "k8sId");
        String cluster = normalizeOptionalIdentity(command.getCluster(), "cluster");
        String issuer = normalizeOptionalIdentity(command.getIssuer(), "issuer");
        if (k8sId != null) {
            updated.setK8sId(k8sId);
        }
        if (cluster != null) {
            updated.setCluster(cluster);
        }
        if (type != null) {
            updated.setType(type);
        }
        if (issuer != null) {
            updated.setIssuer(issuer);
        }
        if (command.getSan() != null) {
            updated.setSan(command.getSan());
        }
        LocalDateTime now = LocalDateTime.now(clock);
        updated.setGmtModified(now);

        K8sCertVO saved = k8sCertRepository.save(refreshExpirationState(updated, now));
        auditCertificate("UPDATE_K8S_CERTIFICATE", saved);
        log.info("K8s certificate updated: {} (id={})", saved.getK8sId(), saved.getId());
        return saved;
    }

    public void deleteCert(DeleteCertDTO command) {
        requireCommand(command);
        log.info("Deleting K8s certificate: {}", command.getId());
        k8sCertRepository.findById(command.getId())
                .orElseThrow(() -> new BusinessException(404, "Certificate not found: " + command.getId()));
        if (!k8sCertRepository.deleteById(command.getId())) {
            throw new BusinessException(404, "Certificate not found: " + command.getId());
        }
        recordAudit("DELETE_K8S_CERTIFICATE", "K8S_CERTIFICATE", String.valueOf(command.getId()), null,
                null);
        log.info("K8s certificate deleted: {}", command.getId());
    }

    private CertType parseCertType(String type) {
        try {
            return CertType.valueOf(type);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(400, "Invalid certificate type: " + type
                    + ". Valid types: TLS, mTLS, ServiceAccount");
        }
    }

    private void requireCommand(Object command) {
        if (command == null) {
            throw new BusinessException(400, "K8s certificate request is required");
        }
    }

    /**
     * The derived issuer must fit {@code issuer VARCHAR(256)} - marker included, so the suffix is
     * subtracted from the budget instead of overflowing the column (the same rule
     * {@code InstanceService} applies to its bounded remark).
     */
    static String boundedIssuer(String issuer) {
        return TextBounds.truncate(issuer, ISSUER_MAX_LENGTH - TRUNCATION_MARKER.length(),
                TRUNCATION_MARKER);
    }

    private String normalizeOptionalIdentity(String value, String field) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new BusinessException(400, "Certificate " + field + " cannot be blank");
        }
        // k8s_id/cluster are VARCHAR(128), issuer VARCHAR(256); an over-long value reached the
        // database and the rejection surfaced as a generic 500.
        int maxLength = "issuer".equals(field) ? ISSUER_MAX_LENGTH : IDENTITY_MAX_LENGTH;
        if (TextBounds.codePointCount(normalized) > maxLength) {
            throw new BusinessException(400,
                    "Certificate " + field + " must not exceed " + maxLength + " characters");
        }
        return normalized;
    }

    private K8sCertVO refreshExpirationState(K8sCertVO cert, LocalDateTime now) {
        K8sCertVO refreshed = copyOf(cert);
        LocalDateTime notAfter = refreshed.getNotAfter();
        if (notAfter == null) {
            return refreshed;
        }

        int daysRemaining = (int) ChronoUnit.DAYS.between(now, notAfter);
        refreshed.setDaysRemaining(daysRemaining);
        if (!notAfter.isAfter(now)) {
            refreshed.setStatus(CertStatus.expired);
        } else if (refreshed.getNotBefore() != null && refreshed.getNotBefore().isAfter(now)) {
            refreshed.setStatus(CertStatus.not_yet_valid);
        } else if (daysRemaining <= EXPIRING_THRESHOLD_DAYS) {
            refreshed.setStatus(CertStatus.expiring);
        } else {
            refreshed.setStatus(CertStatus.valid);
        }
        return refreshed;
    }

    private K8sCertVO copyOf(K8sCertVO cert) {
        K8sCertVO copy = K8sCertVO.builder()
                .k8sId(cert.getK8sId())
                .cluster(cert.getCluster())
                .type(cert.getType())
                .issuer(cert.getIssuer())
                .notBefore(cert.getNotBefore())
                .notAfter(cert.getNotAfter())
                .status(cert.getStatus())
                .daysRemaining(cert.getDaysRemaining())
                .san(cert.getSan())
                .certPem(cert.getCertPem())
                .keyPem(cert.getKeyPem())
                .build();
        copy.setId(cert.getId());
        copy.setGmtCreate(cert.getGmtCreate());
        copy.setGmtModified(cert.getGmtModified());
        return copy;
    }

    private void auditCertificate(String operation, K8sCertVO certificate) {
        recordAudit(operation, "K8S_CERTIFICATE", String.valueOf(certificate.getId()), null,
                "k8sId=" + certificate.getK8sId() + ", cluster=" + certificate.getCluster());
    }

    private X509Certificate parseCertificate(String certPem) {
        try {
            // Let the X.509 reader consume the first PEM block. Joining every block's Base64
            // body fails when the leaf's padding appears before an intermediate certificate.
            byte[] encoded = certPem.contains("-----BEGIN CERTIFICATE-----")
                    ? certPem.getBytes(StandardCharsets.UTF_8)
                    : Base64.getDecoder().decode(certPem.replaceAll("\\s", ""));
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            return (X509Certificate) factory.generateCertificate(new ByteArrayInputStream(encoded));
        } catch (Exception exception) {
            throw new BusinessException(400, "Invalid certificate content, expected a PEM encoded X.509 certificate");
        }
    }

    private List<String> extractSubjectAlternativeNames(X509Certificate certificate) {
        try {
            Collection<List<?>> names = certificate.getSubjectAlternativeNames();
            if (names == null) {
                return List.of();
            }
            return names.stream()
                    .filter(entry -> entry.size() >= 2 && entry.get(1) instanceof String)
                    .map(entry -> (String) entry.get(1))
                    .collect(Collectors.toList());
        } catch (CertificateParsingException exception) {
            log.warn("Failed to parse SANs of certificate {}: {}", certificate.getSubjectX500Principal(),
                    exception.getMessage());
            return List.of();
        }
    }

    private void recordAudit(String operation, String resourceType, String resourceName,
                             String clusterId, String detail) {
        try {
            operationAuditService.record(operation, resourceType, resourceName, clusterId, detail, "SUCCESS", null);
        } catch (Exception auditFailure) {
            log.warn("Failed to record audit operation={} resource={}: {}", operation, resourceName,
                    auditFailure.getMessage());
        }
    }

}
