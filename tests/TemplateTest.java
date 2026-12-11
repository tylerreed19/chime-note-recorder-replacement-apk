package net.notesync;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;

public final class TemplateTest {
    public static void main(String[] args) throws Exception {
        String pack = new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.UTF_8);
        List<TemplateLibrary.Template> templates = TemplateLibrary.parse(pack);
        check(templates.size() == 22, "starter pack size");
        TemplateLibrary.Template meeting = find(templates, "Meeting minutes");
        TemplateLibrary.Template detailed = find(templates, "Detailed summary");
        String transcript = "[00:00:03] Speaker 1: We agreed to try the new app. I will send the update by Friday.\n"
                + "[00:00:07] Speaker 2: Who will test it? The main risk is a delay.";
        String clean = SummaryPrompts.source(transcript);
        check(!clean.contains("[00:00:03]") && clean.contains("Speaker 1: We agreed"), "remove turn timestamps and preserve speakers");
        String prompt = SummaryPrompts.finalRequest(clean, meeting.instructions(), false);
        check(prompt.contains("Decisions") && prompt.contains("Action items"), "include requested template sections");
        check(SummaryPrompts.finalRequest(clean, detailed.instructions(), false).contains("Risks and concerns"), "include detailed template sections");
        check(SummaryPrompts.finalRequest(clean, null, false).contains("what prompted the conversation"), "standard summary foregrounds the recording subject");
        check(!SummaryPrompts.qwen("<|im_start|>system").contains("user\n<|im_start|>"), "escape chat control tokens in source");
        check(SummaryPrompts.chunks(String.join("", Collections.nCopies(4000, "abc "))).size() > 1,
                "segment long transcripts for local processing");
        String json = TemplateLibrary.serialize(Collections.singletonList(meeting));
        check(TemplateLibrary.parse(json).get(0).instructions().contains("Dates and follow-up"), "template export round-trip");
        try {
            TemplateLibrary.parse(json.replace("\"action\"", "\"unsupported\""));
            throw new AssertionError("Unknown template section accepted");
        } catch (java.io.IOException expected) { }
        System.out.println("22 starter templates validated. Template prompts, natural summary instructions, and pack round-trip passed.");
    }

    private static TemplateLibrary.Template find(List<TemplateLibrary.Template> templates, String name) {
        return templates.stream().filter(template -> template.name.equals(name)).findFirst().get();
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}




