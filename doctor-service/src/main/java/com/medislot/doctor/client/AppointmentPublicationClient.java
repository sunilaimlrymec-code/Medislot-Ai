package com.medislot.doctor.client;

import com.medislot.doctor.dto.Publication;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

@FeignClient(name = "schedulePublication", url = "${APPOINTMENT_SERVICE_URL:http://localhost:8083}")
public interface AppointmentPublicationClient {
    @PutMapping("/internal/v1/doctors/{doctorId}/schedule-publications")
    Publication.Decision publish(@PathVariable("doctorId") String doctorId, @RequestBody Publication command,
                                 @RequestHeader("Authorization") String serviceBearer);
}
