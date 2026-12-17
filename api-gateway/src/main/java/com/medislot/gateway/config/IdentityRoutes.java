package com.medislot.gateway.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class IdentityRoutes {
    @Bean
    RouteLocator assistantRoutes(RouteLocatorBuilder builder,
            @Value("${ASSISTANT_SERVICE_URL:http://127.0.0.1:8086}") String url) {
        return builder.routes().route("assistant", route -> route
                .path("/api/v1/assistant/messages").uri(url)).build();
    }

    @Bean
    RouteLocator patientIdentityRouteLocator(RouteLocatorBuilder builder,
                                @Value("${PATIENT_SERVICE_URL:http://localhost:8081}") String patientServiceUrl) {
        return builder.routes().route("patient-identity", route -> route
                .path("/api/v1/auth/register", "/api/v1/auth/login", "/api/v1/patients/me",
                        "/api/v1/admin/doctor-accounts", "/api/v1/admin/patients", "/api/v1/admin/patients/**")
                .uri(patientServiceUrl)).build();
    }

    @Bean
    RouteLocator appointmentRoutes(RouteLocatorBuilder builder,
                                 @Value("${APPOINTMENT_SERVICE_URL:http://localhost:8083}") String url) {
        return builder.routes().route("appointments", route -> route
                .path("/api/v1/slots", "/api/v1/appointments", "/api/v1/appointments/**",
                        "/api/v1/appointment-proposals/{id}/confirm").uri(url)).build();
    }

    @Bean
    RouteLocator billingRoutes(RouteLocatorBuilder builder,
                              @Value("${BILLING_SERVICE_URL:http://localhost:8084}") String url) {
        return builder.routes().route("billing", route -> route
                .path("/api/v1/bills", "/api/v1/bills/**", "/api/v1/admin/bills").uri(url)).build();
    }

    @Bean
    RouteLocator doctorRoutes(RouteLocatorBuilder builder,
                            @Value("${DOCTOR_SERVICE_URL:http://localhost:8082}") String url) {
        return builder.routes().route("doctor-directory", route -> route
                .path("/api/v1/doctors", "/api/v1/doctors/**").uri(url)).build();
    }
}
