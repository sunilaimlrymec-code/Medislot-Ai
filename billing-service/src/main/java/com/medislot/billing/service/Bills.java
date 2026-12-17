package com.medislot.billing.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;

import com.medislot.billing.dto.*;
import com.medislot.billing.entity.Bill;
import com.medislot.billing.repository.BillRepository;
import com.medislot.billing.service.BillingIdentity.Caller;
import com.medislot.billing.service.BillingIdentity.Role;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class Bills {
    private final BillRepository bills;

    public Bills(BillRepository bills) {
        this.bills = bills;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void issue(String appointmentId, BillRequest request) {
        String patientId = request.patientId().toString();
        String doctorId = request.doctorId().toString();
        var fee = request.consultationFee();
        bills.insertOnce(appointmentId, patientId, doctorId, fee);
        var bill = bills.findByAppointmentId(appointmentId).orElseThrow();
        if (!patientId.equals(bill.getPatientId()) || !doctorId.equals(bill.getDoctorId())
                || fee.compareTo(bill.getConsultationFee()) != 0) {
            throw conflict("The appointment already has a bill with different details.");
        }
    }

    @Transactional(readOnly = true)
    public BillView get(Caller caller, String id) {
        var bill = bills.findById(id).orElseThrow(Bills::missing);
        if (caller.role() != Role.ADMIN) {
            requireOwner(caller, bill);
        }
        return BillView.from(bill);
    }

    @Transactional(readOnly = true)
    public PageView<BillView> history(Caller caller, int page, int size, Bill.Status status) {
        requireRole(caller, Role.PATIENT);
        var request = pageRequest(page, size);
        var result = status == null ? bills.findByPatientId(caller.patientId(), request)
                : bills.findByPatientIdAndStatus(caller.patientId(), status, request);
        return PageView.from(result.map(BillView::from));
    }

    @Transactional(readOnly = true)
    public PageView<BillView> adminList(Caller caller, int page, int size) {
        requireRole(caller, Role.ADMIN);
        return PageView.from(bills.findAll(pageRequest(page, size)).map(BillView::from));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BillView pay(Caller caller, String id, String key) {
        requireRole(caller, Role.PATIENT);
        var bill = bills.lockById(id).orElseThrow(Bills::missing);
        requireOwner(caller, bill);
        String hash = hashKey(key);
        if (bill.getStatus() == Bill.Status.PAID && hash.equals(bill.getPaymentKeyHash())) {
            return BillView.from(bill);
        }
        if (bill.getStatus() != Bill.Status.PENDING) {
            throw conflict("Only pending bills can be paid.");
        }
        var now = LocalDateTime.ofInstant(Instant.now().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
        bill.pay(hash, now);
        bills.flush();
        return BillView.from(bill);
    }

    private static PageRequest pageRequest(int page, int size) {
        return PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
    }

    private static void requireRole(Caller caller, Role role) {
        if (caller.role() != role) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access is forbidden.");
        }
    }

    private static void requireOwner(Caller caller, Bill bill) {
        requireRole(caller, Role.PATIENT);
        if (!bill.getPatientId().equals(caller.patientId())) {
            throw missing();
        }
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "The bill was not found.");
    }

    private static ResponseStatusException conflict(String detail) {
        return new ResponseStatusException(HttpStatus.CONFLICT, detail);
    }

    private static String hashKey(String key) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(key.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
