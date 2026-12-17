package com.medislot.ai.service;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/** Local, deterministic classification for safety and common healthcare/MediSlot intents. */
final class HealthcareIntent {
    enum Kind { EMERGENCY, DIAGNOSIS, PRESCRIPTION, AVAILABILITY, DOCTOR_SEARCH, EDUCATION, NONE }

    private static final Pattern EMERGENCY = Pattern.compile(
            "\\b(?:severe|crushing|sudden)\\s+(?:chest pain|chest pressure)\\b|"
            + "\\b(?:chest pain|chest pressure)\\b.*\\b(?:severe|crushing|sudden)\\b|"
            + "\\b(?:i have|i'm having|experiencing)\\b.{0,25}\\b(?:chest pain|chest pressure|trouble breathing)\\b|"
            + "\\b(?:cannot breathe|can't breathe|trouble breathing|difficulty breathing|unconscious|"
            + "heavy bleeding|signs of stroke)\\b");
    private static final Pattern DIAGNOSIS = Pattern.compile(
            "\\b(?:do i have|could i have|could this be|might this be|am i (?:sick|having)|what do i have|is this|is it|are these)\\b");
    private static final Pattern PRESCRIPTION = Pattern.compile(
            "\\b(?:prescrib\\w*|dosage|dose|(?:should|can) i take|recommend\\w* (?:a )?(?:medicine|medication|drug)|"
            + "what (?:medicine|medication|drug) (?:should|can) i take|"
            + "(?:medicine|medication) for my)\\b");
    private static final Pattern AVAILABLE = Pattern.compile(
            "\\b(?:available|availability|aviable|availabe|avialable|availble)\\b");
    private static final Pattern SLOT_LOOKUP = Pattern.compile(
            "\\b(?:show|check|view|list|find|get|see)\\b.*\\bslots?\\b");
    private static final Pattern SEARCH_ACTION = Pattern.compile("\\b(?:find|search|show|list)\\b");
    private static final Pattern SPECIALIST = Pattern.compile(
            "\\b(?:dermatolog\\w*|cardiolog\\w*|neurolog\\w*|orthop\\w*|pediatric\\w*|dentist\\w*|"
            + "ophthalmolog\\w*|gynecolog\\w*|psychiatr\\w*|urolog\\w*|skin specialist|heart specialist)\\b");
    private static final Pattern HEALTH = Pattern.compile(
            "\\b(?:doctor|physician|hospital|medical|health|speciali[sz]ation|specialist|fever|cold|cough|"
            + "headache|migraine|acne|pimples?|skin|rash|allerg\\w*|symptom\\w*|cause\\w*|prevent\\w*|"
            + "precaution\\w*|nutrition|hydration|water intake|hygiene|sleep|healthy habit\\w*|"
            + "dermatolog\\w*|cardiolog\\w*|neurolog\\w*|orthop\\w*|pediatric\\w*|dentist\\w*|"
            + "ophthalmolog\\w*|gynecolog\\w*|psychiatr\\w*|urolog\\w*|terminology)\\b");
    private static final Pattern EDUCATIONAL_QUESTION = Pattern.compile(
            "\\b(?:what|why|how|which|who|wt|symptom\\w*|cause\\w*|precaution\\w*|prevent\\w*|explain|"
            + "definition|meaning|take care|healthy habit\\w*)\\b");
    private static final Pattern CONDITION = Pattern.compile(
            "\\b(?:dengue|fever|cold|flu|covid|infection|illness|disease|condition|symptom\\w*|rash|eczema|"
            + "acne|pimples?|allerg\\w*|headache|migraine|cough|chest pain|stomach pain|diabetes|asthma)\\b");
    private static final Pattern FOLLOW_UP = Pattern.compile(
            "^(?:what about )?(?:today|tomorrow|day after tomorrow|(?:the )?next day|next week|(?:next )?(?:mon|tues|wednes|thurs|fri|satur|sun)day|\\d{1,2}(?:st|nd|rd|th)?(?:\\s+[a-z]+)?(?:\\s+\\d{4})?)$");

    private HealthcareIntent() { }

    static Kind classify(String raw, boolean hasFocusedDoctor) {
        var text = normalize(raw);
        if (EMERGENCY.matcher(text).find()) { return Kind.EMERGENCY; }
        if (DIAGNOSIS.matcher(text).find() && CONDITION.matcher(text).find()) { return Kind.DIAGNOSIS; }
        if (PRESCRIPTION.matcher(text).find()) { return Kind.PRESCRIPTION; }
        if (text.matches("(?:please )?(?:(?:show|list|find)(?: me)? )?(?:available )?doctors?|(?:consultation )?fees?")
                || isDoctorSearch(text)) { return Kind.DOCTOR_SEARCH; }
        if (AVAILABLE.matcher(text).find() || SLOT_LOOKUP.matcher(text).find()
                || (hasFocusedDoctor && FOLLOW_UP.matcher(text).matches())) {
            return Kind.AVAILABILITY;
        }
        if (text.matches("skin problems?|fever|pimples?|acne|headache")) { return Kind.EDUCATION; }
        if (HEALTH.matcher(text).find() && EDUCATIONAL_QUESTION.matcher(text).find()
                && !text.matches("^(?:please )?(?:find|search|show|list)(?: me)? (?:available )?(?:doctors?|specialists?)$")) {
            return Kind.EDUCATION;
        }
        return Kind.NONE;
    }

    static boolean isDoctorSearch(String text) {
        var normalized = normalize(text);
        return SEARCH_ACTION.matcher(normalized).find() && SPECIALIST.matcher(normalized).find()
                && !Pattern.compile("\\b(?:slots?|availability)\\b").matcher(normalized).find();
    }

    static boolean hasEducationIntent(String text) {
        var normalized = normalize(text);
        return HEALTH.matcher(normalized).find()
                && Pattern.compile("\\b(?:what|why|how|symptoms?|causes?|precautions?|explain)\\b").matcher(normalized).find();
    }

    static Optional<String> searchSpecialty(String raw) {
        var text = normalize(raw);
        if (text.matches("(?s).*\\b(?:dermatolog\\w*|skin specialist)\\b.*")) { return Optional.of("dermatology"); }
        if (text.matches("(?s).*\\b(?:cardiolog\\w*|heart specialist)\\b.*")) { return Optional.of("cardiology"); }
        if (text.matches("(?s).*\\bneurolog\\w*\\b.*")) { return Optional.of("neurology"); }
        if (text.matches("(?s).*\\borthop\\w*\\b.*")) { return Optional.of("orthopedics"); }
        if (text.matches("(?s).*\\bpediatric\\w*\\b.*")) { return Optional.of("pediatrics"); }
        if (text.matches("(?s).*\\bdentist\\w*\\b.*")) { return Optional.of("dentistry"); }
        if (text.matches("(?s).*\\bophthalmolog\\w*\\b.*")) { return Optional.of("ophthalmology"); }
        if (text.matches("(?s).*\\bgynecolog\\w*\\b.*")) { return Optional.of("gynecology"); }
        if (text.matches("(?s).*\\bpsychiatr\\w*\\b.*")) { return Optional.of("psychiatry"); }
        if (text.matches("(?s).*\\burolog\\w*\\b.*")) { return Optional.of("urology"); }
        return Optional.empty();
    }

    static String normalize(String text) {
        return text.toLowerCase(Locale.ROOT)
                .replaceAll("\\b(?:wt|wat|wht)\\b", "what")
                .replaceAll("\\b(?:doc|drs|doct[aeo]r|doctr|doctro|dctor)(s?)\\b", "doctor$1")
                .replaceAll("\\b(?:tmrw|tmr|tomorow|tomm?or+ow)\\b", "tomorrow")
                .replaceAll("\\b(?:shw|sho)\\b", "show")
                .replaceAll("\\bbil(s?)\\b", "bill$1")
                .replaceAll("\\b(?:appt|appointmnt|appoinment)(s?)\\b", "appointment$1")
                .replaceAll("\\b(?:simptom|symtom|symptm)(s?)\\b", "symptom$1")
                .replaceAll("\\b(?:fevr|feaver|fver)\\b", "fever")
                .replaceAll("\\bproblm(s?)\\b", "problem$1")
                .replaceAll("\\bconsult(?:a|at)ion\\b|\\bconsulation\\b", "consultation")
                .replaceAll("\\b(?:avilable|avlbl|avail|avalible|avaiable|availabel)\\b", "available")
                .replaceAll("\\baviable\\b|\\bavailabe\\b|\\bavialable\\b|\\bavailble\\b", "available")
                .replaceAll("\\s+", " ").strip();
    }
}
