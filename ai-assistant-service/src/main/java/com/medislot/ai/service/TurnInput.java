package com.medislot.ai.service;

import java.time.*;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import com.medislot.ai.service.Conversations.Range;
import com.medislot.ai.service.Conversations.Session;

/** Builds the only patient-originated text allowed into the provider request. */
final class TurnInput {
    private static final ZoneId LOCAL_ZONE = ZoneId.of("Asia/Kolkata");
    private static final Pattern WORD = Pattern.compile("[a-z]+");
    private static final Pattern UUID_TEXT = Pattern.compile("(?i)\\b[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\b");
    private static final Pattern ID_LABEL = Pattern.compile("(?s).*\\b(doctor|appointment|slot)(?:\\s+(?:details|for|id))*\\s*$");
    private static final Pattern NUMBERED_DOCTOR = Pattern.compile("\\bdoctor\\s*([0-9]{1,3})\\b");
    private static final Pattern BOOK_SLOT = Pattern.compile("\\b(?:book|booking)(?: a| the)? slot\\s*([0-9]{1,3})\\b");
    private static final Pattern SELECT_SLOT = Pattern.compile("select slot " + UUID_TEXT.pattern());
    private static final Pattern SLOT_INTENT = Pattern.compile("\\b(available|availability|slots?|book|booking|select)\\b");
    private static final Pattern OTHER_INTENT = Pattern.compile("\\b(details|profile|credentials|fee|fees|cost|price|reschedule|move|change|switch|cancel|cancellation)\\b");
    private static final Pattern DATE = Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}\\b");
    private static final Pattern MONTH_DAY = Pattern.compile(
            "\\b(january|february|march|april|may|june|july|august|september|october|november|december) (\\d{1,2})(?:st|nd|rd|th)?\\b");
    private static final Pattern DAY_MONTH_YEAR = Pattern.compile(
            "\\b(\\d{1,2})(?:st|nd|rd|th)?\\s+(january|february|march|april|may|june|july|august|september|october|november|december)\\s+(\\d{4})\\b");
    private static final Pattern MONTH_DAY_YEAR = Pattern.compile(
            "\\b(january|february|march|april|may|june|july|august|september|october|november|december)\\s+(\\d{1,2})(?:st|nd|rd|th)?\\s+(\\d{4})\\b");
    private static final Pattern TIME = Pattern.compile("\\b(\\d{1,2}):(\\d{2})(?:\\s*(am|pm))?\\b");
    private static final Pattern CREDENTIAL = Pattern.compile("(?i)\\b(password|passcode|credential|bearer|jwt|api[ -]?key|secret|access[ -]?token)\\b");
    private static final Set<String> SPECIALTIES = Set.of("cardiology", "dermatology", "neurology", "orthopedics",
            "pediatrics", "dentistry", "ophthalmology", "gynecology", "psychiatry", "urology", "general medicine");
    private static final Set<String> WORDS = Set.of(
            ("i me my we can could would please want need prefer looking look find search show list which what who when "
            + "is are there any a an the for of on at from to with in and or not no do does available availability "
            + "doctor doctors dr specialist specialists details profile credentials consultation fee fees cost price "
            + "slot slots time times morning afternoon evening today tomorrow next week day date earlier later earliest "
            + "book booking appointment appointments history upcoming past status reschedule move change switch another "
            + "different cancel cancellation confirm yes it this that one first second third fourth fifth option select "
            + "how why about explain help steps use app guide instructions visit visits meeting schedule see "
            + "paid unpaid charges charged owe dues balance receipt receipts amount money costed spending "
            + "health healthy symptoms causes prevention precautions skin pain problem problems care avoid tips "
            + "common reasons happens happen fever cough rash acne pimples cold flu sleep nutrition "
            + "same those now instead general physician cardiologist dermatologist neurologist pediatrician dentist "
            + "orthopedic ophthalmologist gynecologist psychiatrist urologist").split(" "));
    private static final Set<String> ACKNOWLEDGEMENTS = Set.of("yes", "confirm", "yes please", "confirm it",
            "book it now", "confirm booking", "yes confirm");

    final java.util.List<UUID> explicitIds;
    private final String explicitType;
    final UUID namedDoctor;
    final UUID namedSlot;
    final List<String> doctorChoices;
    final boolean invalidDoctorNumber;
    final boolean viewDoctorSlots;
    final boolean bookListedSlot;
    final Range range;
    final String prompt;
    final boolean acknowledgement;

    TurnInput(String message, Session session) {
        var input = HealthcareIntent.normalize(message);
        acknowledgement = ACKNOWLEDGEMENTS.contains(input.replaceAll("[.!?]+$", ""));
        var ids = UUID_TEXT.matcher(input).results().limit(2).toList();
        explicitIds = ids.stream().map(match -> UUID.fromString(match.group())).toList();
        var label = ids.size() == 1 ? ID_LABEL.matcher(input.substring(0, ids.getFirst().start())) : null;
        explicitType = label != null && label.matches() ? label.group(1) : null;
        var numbers = NUMBERED_DOCTOR.matcher(input).results().map(match -> match.group(1)).distinct().toList();
        int number = numbers.isEmpty() ? -1 : Integer.parseInt(numbers.getFirst());
        invalidDoctorNumber = numbers.size() > 1 || number == 0 || number > session.doctors.size();
        var nameWords = normalizeName(input).split(" ");
        var matches = number > 0 && !invalidDoctorNumber ? List.of(session.doctors.get(number - 1))
                : ids.isEmpty() ? matchDoctors(nameWords, session) : List.<Conversations.DoctorReference>of();
        doctorChoices = matches.stream().map(Conversations.DoctorReference::name).toList();
        namedDoctor = matches.size() == 1 ? matches.getFirst().id() : null;
        var slotNumber = BOOK_SLOT.matcher(input);
        boolean numberedSlot = slotNumber.find();
        int slotIndex = numberedSlot ? Integer.parseInt(slotNumber.group(1)) - 1 : -1;
        bookListedSlot = numberedSlot || SELECT_SLOT.matcher(input).matches();
        namedSlot = numberedSlot
                ? (slotIndex >= 0 && slotIndex < session.slots.size() ? session.slots.get(slotIndex).id() : null)
                : findSlotByTime(input, session);
        viewDoctorSlots = selected("doctor") != null && !OTHER_INTENT.matcher(input).find()
                && (SLOT_INTENT.matcher(input).find() || number >= 0
                    || doctorChoices.stream().anyMatch(name -> matchingNameWords(nameWords, name) == nameWords.length));
        range = readRange(input, session);

        var words = WORD.matcher(input);
        var safe = new ArrayList<String>();
        while (words.find() && safe.size() < 65) {
            var word = words.group();
            if (WORDS.contains(word) || SPECIALTIES.contains(word) || word.equals("medicine")) { safe.add(word); }
        }
        var specialties = new LinkedHashSet<String>();
        for (var specialty : SPECIALTIES) {
            if (input.contains(specialty)) { specialties.add(specialty); }
        }
        var options = new ArrayList<String>();
        for (int index = 0; index < session.doctors.size(); index++) { options.add("doctor" + (index + 1)); }
        for (int index = 0; index < session.slots.size(); index++) { options.add("slot" + (index + 1)); }
        for (int index = 0; index < session.appointments.size(); index++) { options.add("appointment" + (index + 1)); }
        if (namedDoctor != null || namedSlot != null || !explicitIds.isEmpty()) { options.add("selected"); }
        if (session.focusedDoctor != null || session.focusedAppointment != null) { options.add("current"); }
        // No raw message, UUID, date, name, patient record, or tool payload leaves the service.
        prompt = "Request words: " + String.join(" ", safe)
                + "\nKnown specialties: " + String.join(", ", specialties)
                + "\nAvailable references: " + String.join(", ", options)
                + "\nRequested date available locally: " + (range != null);
    }

    static boolean containsCredential(String message, String bearer) {
        return CREDENTIAL.matcher(message).find() || (bearer != null && !bearer.isEmpty() && message.contains(bearer));
    }

    static boolean isSpecialty(String value) { return SPECIALTIES.contains(value); }

    private static List<Conversations.DoctorReference> matchDoctors(String[] input, Session session) {
        var normalized = String.join(" ", input);
        var fullMatches = session.doctors.stream()
                .filter(doctor -> containsPhrase(normalized, normalizeName(doctor.name()))).toList();
        if (!fullMatches.isEmpty()) { return fullMatches; }
        int best = 0;
        var matches = new ArrayList<Conversations.DoctorReference>();
        for (var doctor : session.doctors) {
            int score = matchingNameWords(input, doctor.name());
            if (score == 0 || score < best) { continue; }
            if (score > best) { matches.clear(); }
            best = score;
            matches.add(doctor);
        }
        return matches;
    }

    private static int matchingNameWords(String[] input, String name) {
        var parts = normalizeName(name).split(" ");
        int longest = 0;
        for (int start = 0; start < input.length; start++) {
            if (input[start].length() < 2 || WORDS.contains(input[start]) || SPECIALTIES.contains(input[start])) { continue; }
            for (int part = 0; part < parts.length; part++) {
                int length = 0;
                while (start + length < input.length && part + length < parts.length) {
                    var word = input[start + length];
                    var namePart = parts[part + length];
                    if (!word.equals(namePart) && !(word.length() >= 3 && namePart.startsWith(word))) { break; }
                    length++;
                }
                longest = Math.max(longest, length);
            }
        }
        return longest;
    }

    private static String normalizeName(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{M}]+", " ")
                .replaceAll("\\b(?:dr|doctor)\\b", " ").strip().replaceAll(" +", " ");
    }

    private static boolean containsPhrase(String text, String phrase) {
        return !phrase.isBlank() && (" " + text + " ").contains(" " + phrase + " ");
    }

    UUID selected(String type) {
        if (type.equals("doctor") && namedDoctor != null) { return namedDoctor; }
        if (type.equals("slot") && namedSlot != null) { return namedSlot; }
        if (explicitIds.isEmpty()) { return null; }
        if (explicitType != null && !explicitType.equals(type)) { return null; }
        return type.equals("slot") ? explicitIds.getLast() : explicitIds.getFirst();
    }

    private static UUID findSlotByTime(String input, Session session) {
        var match = TIME.matcher(input);
        if (!match.find()) { return null; }
        int hour = Integer.parseInt(match.group(1));
        int minute = Integer.parseInt(match.group(2));
        var period = match.group(3);
        if (period != null) {
            if (hour < 1 || hour > 12) { return null; }
            hour = hour % 12 + (period.equals("pm") ? 12 : 0);
        }
        if (hour > 23 || minute > 59) { return null; }
        var time = LocalTime.of(hour, minute);
        var matches = session.slots.stream().filter(slot -> slot.start().atZone(LOCAL_ZONE).toLocalTime().equals(time)).toList();
        return matches.size() == 1 ? matches.getFirst().id() : null;
    }

    private static Range readRange(String input, Session session) {
        var contextual = input.startsWith("what about ") || input.endsWith("next day");
        var today = contextual && session.focusedDoctor != null && session.range != null
                ? session.range.from().atZone(LOCAL_ZONE).toLocalDate() : LocalDate.now(LOCAL_ZONE);
        if (input.endsWith("day after tomorrow")) { return range(today.plusDays(2), today.plusDays(3)); }
        if (input.endsWith("next day")) { return range(today.plusDays(1), today.plusDays(2)); }
        for (var weekday : DayOfWeek.values()) {
            if (input.matches(".*\\b" + weekday.name().toLowerCase(Locale.ROOT) + "\\b.*")) {
                var date = today.with(java.time.temporal.TemporalAdjusters.next(weekday));
                return range(date, date.plusDays(1));
            }
        }
        var dates = DATE.matcher(input);
        try {
            if (dates.find()) {
                var start = LocalDate.parse(dates.group());
                var end = dates.find() ? LocalDate.parse(dates.group()) : start;
                return end.isBefore(start) || end.isAfter(start.plusDays(30)) ? null : range(start, end.plusDays(1));
            }
            var dayMonthYear = DAY_MONTH_YEAR.matcher(input);
            if (dayMonthYear.find()) {
                var date = LocalDate.of(Integer.parseInt(dayMonthYear.group(3)),
                        Month.valueOf(dayMonthYear.group(2).toUpperCase(Locale.ROOT)), Integer.parseInt(dayMonthYear.group(1)));
                return range(date, date.plusDays(1));
            }
            var monthDayYear = MONTH_DAY_YEAR.matcher(input);
            if (monthDayYear.find()) {
                var date = LocalDate.of(Integer.parseInt(monthDayYear.group(3)),
                        Month.valueOf(monthDayYear.group(1).toUpperCase(Locale.ROOT)), Integer.parseInt(monthDayYear.group(2)));
                return range(date, date.plusDays(1));
            }
            var monthDay = MONTH_DAY.matcher(input);
            if (monthDay.find()) {
                var month = Month.valueOf(monthDay.group(1).toUpperCase(Locale.ROOT));
                var date = LocalDate.of(today.getYear(), month, Integer.parseInt(monthDay.group(2)));
                if (date.isBefore(today)) { date = date.plusYears(1); }
                return range(date, date.plusDays(1));
            }
        } catch (DateTimeException | NumberFormatException invalid) {
            return null;
        }
        if (input.matches("(?s).*\\btomorrow\\b.*")) { return range(today.plusDays(1), today.plusDays(2)); }
        if (input.matches("(?s).*\\btoday\\b.*")) { return range(today, today.plusDays(1)); }
        if (input.matches("(?s).*\\bnext week\\b.*")) { return range(today.plusDays(1), today.plusDays(8)); }
        return null;
    }

    private static Range range(LocalDate first, LocalDate exclusiveEnd) {
        return new Range(first.atStartOfDay(LOCAL_ZONE).toInstant(), exclusiveEnd.atStartOfDay(LOCAL_ZONE).toInstant());
    }
}
