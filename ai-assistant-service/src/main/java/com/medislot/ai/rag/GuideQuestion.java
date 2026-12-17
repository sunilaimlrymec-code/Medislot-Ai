package com.medislot.ai.rag;

import java.util.regex.Pattern;

/** Convert help requests to fixed public questions. Raw patient messages stay local. */
public enum GuideQuestion {
    BOOK("How do I book and confirm an appointment?", "appointment-guide.md"),
    CANCEL("How do I cancel an appointment?", "cancellation-rescheduling.md"),
    MOVE("How do I reschedule an appointment?", "cancellation-rescheduling.md"),
    BILL("How are bills generated and where can I view them?", "billing-guide.md"),
    PAY("How do I make a simulated payment?", "billing-guide.md"),
    DOCTORS("How do I find doctors by specialization?", "doctor-specializations.md"),
    SLOTS("Why is an appointment slot missing?", "patient-faq.md"),
    CONFIRM("What if my proposal expired or the result is unclear?", "patient-faq.md"),
    PROFILE("Where can I see my profile and dashboard?", "application-guide.md"),
    CHAT("How do I use the assistant and manage chat history?", "application-guide.md"),
    PRIVACY("What information should I keep out of chat?", "privacy-security.md"),
    UNKNOWN("", "");

    final String question;
    final String source;
    GuideQuestion(String question, String source) {
        this.question = question;
        this.source = source;
    }

    private static final Pattern HELP = Pattern.compile(
            "^(?:please )?(?:(?:tell|show) me |explain )?(?:how (?!much|many)|where (?:do|can|is|are|to)|"
            + "why |what (?:is|are|if|does|can|should)|can i |when (?:is|are|do|does)|help\\b|guide\\b|faq\\b|explain\\b)"
            + "|\\b(?:guide|faq|instructions|tutorial|policy|steps|how to)\\b");
    private static final Pattern LIVE = Pattern.compile(
            "\\b(?:how much|how many|what do i owe|what (?:is|are) my|when (?:was|were|is|are) my|which doctors|"
            + "available now|bill #?\\d+|doctor #?\\d+|slot #?\\d+)\\b");

    public static GuideQuestion match(String text) {
        if (LIVE.matcher(text).find()) { return null; }
        if (text.matches(".*\\b(proposal (?:has )?expired|expired proposal|missing slot|no slots showing)\\b.*")) {
            return text.contains("proposal") ? CONFIRM : SLOTS;
        }
        if (!HELP.matcher(text).find()) { return null; }
        if (text.matches(".*\\b(refunds?|penalt\\w*|deadlines?|insurance|discounts?|charges?|cancellation fees?|"
                + "how long|how late|how soon|how early|how often|how far|cutoff|time limit)\\b.*")) { return UNKNOWN; }
        if (text.matches(".*\\b(privacy|security|safe|secure|private|sensitive|share|personal|log out)\\b.*")) { return PRIVACY; }
        if (text.matches(".*\\b(expir\\w*|unclear|uncertain|unsure|failed confirmation)\\b.*")) { return CONFIRM; }
        if (text.matches(".*\\b(reschedul\\w*|move|change the time|change my appointment)\\b.*")) { return MOVE; }
        if (text.matches(".*\\bcancel\\w*\\b.*")) { return CANCEL; }
        if (text.matches(".*\\b(pay|payments?|paying|card)\\b.*")) { return PAY; }
        if (text.matches(".*\\b(bills?|billing|invoices?)\\b.*")) { return BILL; }
        if (text.matches(".*\\b(slots?|availability)\\b.*") && text.matches(".*\\b(why|missing|unavailable|no)\\b.*")) { return SLOTS; }
        if (text.matches(".*\\b(book\\w*|schedule|confirm|reserve|slots?)\\b.*")) { return BOOK; }
        if (text.matches(".*\\b(doctors?|special\\w*|directory)\\b.*")) { return DOCTORS; }
        if (text.matches(".*\\b(profile|dashboard|overview|history|appointments)\\b.*") && !text.contains("chat")) { return PROFILE; }
        if (text.matches(".*\\b(chat\\w*|assistant|medislot|app|widget|help|faq)\\b.*")) { return CHAT; }
        return UNKNOWN;
    }
}
