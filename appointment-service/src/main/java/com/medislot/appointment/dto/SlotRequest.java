package com.medislot.appointment.dto;

import java.util.UUID;
import jakarta.validation.constraints.NotNull;

public record SlotRequest(@NotNull UUID slotId) { }
