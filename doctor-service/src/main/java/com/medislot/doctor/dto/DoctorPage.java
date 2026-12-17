package com.medislot.doctor.dto;

import java.util.List;

public record DoctorPage(List<DoctorProfile> items, int page, int size, long totalElements) { }
