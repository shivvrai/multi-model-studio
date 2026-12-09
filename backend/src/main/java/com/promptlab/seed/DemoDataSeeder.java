package com.promptlab.seed;

import com.promptlab.common.Jsons;
import com.promptlab.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Creates the five demo users (one per role), the sample prompts in resources/samples/prompts and the sample eval suites in
 * resources/samples/evals, only when missing.
 * All names, salaries and employers are fictional.
 */
@Component
public class DemoDataSeeder implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

    private final JdbcClient jdbc;
    private final PasswordEncoder encoder;
    private final AppProperties props;

    public DemoDataSeeder(JdbcClient jdbc, PasswordEncoder encoder, AppProperties props) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.props = props;
    }

    record DemoUser(String username, String name, List<String> roles) {}

    static final List<DemoUser> USERS = List.of(
            new DemoUser("admin", "Asha Admin (demo)", List.of("ADMIN")),
            new DemoUser("creator", "Chirag Creator (demo)", List.of("PROMPT_CREATOR")),
            new DemoUser("writer", "Wren Writer (demo)", List.of("PROMPT_WRITER")),
            new DemoUser("consumer", "Kabir Consumer (demo)", List.of("CONSUMER")),
            new DemoUser("analyst", "Anya Analyst (demo)", List.of("ANALYST")));

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (!props.seedDemoUsers()) return;
        Long ws = jdbc.sql("SELECT id FROM workspaces WHERE name = 'Demo Workspace'").query(Long.class).optional().orElse(null);
        if (ws == null) return;
        int created = 0;
        for (DemoUser u : USERS) {
            boolean exists = jdbc.sql("SELECT count(*) FROM users WHERE username = ?").param(u.username()).query(Long.class).single() > 0;
            if (exists) continue;
            long id = jdbc.sql("INSERT INTO users (workspace_id, username, display_name, password_hash) VALUES (?,?,?,?) RETURNING id")
                    .param(ws).param(u.username()).param(u.name()).param(encoder.encode(props.demoPassword())).query(Long.class).single();
            for (String r : u.roles())
                jdbc.sql("INSERT INTO user_roles (user_id, role_id) SELECT ?, id FROM roles WHERE name = ?").param(id).param(r).update();
            jdbc.sql("INSERT INTO project_members (project_id, user_id) SELECT p.id, ? FROM projects p WHERE p.workspace_id = ? AND p.name = 'Payroll Extraction'")
                    .param(id).param(ws).update();
            created++;
        }
        if (created > 0) log.info("Created {} demo users (local demo authentication; change PROMPTLAB_DEMO_PASSWORD for anything shared)", created);
        seedPrompts(ws);
        seedEvalSuites(ws);
    }

    /**
     * Adds each sample eval suite from {@link SampleEvals} whose prompt exists and which was never added before (a suite
     * someone deleted, which only archives it, is not re-created).
     */
    private void seedEvalSuites(long ws) {
        Long owner = jdbc.sql("SELECT id FROM users WHERE username = 'creator'").query(Long.class).optional().orElse(null);
        if (owner == null) return;
        int added = 0;
        for (SampleEvals.Suite se : SampleEvals.load()) {
            Long promptId = jdbc.sql("SELECT id FROM prompts WHERE workspace_id = ? AND lower(name) = lower(?)")
                    .param(ws).param(se.prompt()).query(Long.class).optional().orElse(null);
            if (promptId == null) continue;
            boolean exists = jdbc.sql("SELECT count(*) FROM eval_suites WHERE prompt_id = ? AND lower(name) = lower(?)")
                    .param(promptId).param(se.name()).query(Long.class).single() > 0;
            if (exists) continue;
            long sid = jdbc.sql("INSERT INTO eval_suites (workspace_id, prompt_id, name, description, created_by) VALUES (?,?,?,?,?) RETURNING id")
                    .param(ws).param(promptId).param(se.name()).param(se.description()).param(owner).query(Long.class).single();
            int pos = 0;
            for (SampleEvals.Case c : se.cases()) {
                jdbc.sql("INSERT INTO eval_cases (suite_id, name, variable_values, expected_output, checks, position) VALUES (?,?,?::jsonb,?,?::jsonb,?)")
                        .param(sid).param(c.name()).param(Jsons.write(c.variableValues())).param(c.expectedOutput())
                        .param(Jsons.write(c.checks())).param(pos++).update();
            }
            added++;
        }
        if (added > 0) log.info("Added {} sample eval suites (synthetic data)", added);
    }

    /** Adds each sample prompt from {@link SamplePrompts} that the workspace doesn't have yet (matched by name). */
    private void seedPrompts(long ws) {
        Long owner = jdbc.sql("SELECT id FROM users WHERE username = 'creator'").query(Long.class).optional().orElse(null);
        if (owner == null) return;
        int added = 0;
        for (SamplePrompts.Sample sp : SamplePrompts.load()) {
            if (sp.file() != null && (sp.file().startsWith("01-") || sp.file().startsWith("02-")
                    || sp.file().startsWith("03-") || sp.file().startsWith("04-") || sp.file().startsWith("05-"))) {
                continue;
            }
            boolean exists = jdbc.sql("SELECT count(*) FROM prompts WHERE workspace_id = ? AND lower(name) = lower(?)")
                    .param(ws).param(sp.name()).query(Long.class).single() > 0;
            if (exists) continue;
            List<String> memTypes = sp.memoryTypes() != null
                    ? sp.memoryTypes()
                    : com.promptlab.prompts.PromptService.defaultMemoryTypesForCategory(sp.category());
            String icon = sp.icon() != null && !sp.icon().isBlank()
                    ? sp.icon()
                    : com.promptlab.prompts.PromptService.defaultIconForCategory(sp.category());
            long pid = jdbc.sql("""
                    INSERT INTO prompts (workspace_id, owner_id, name, description, category, status, memory_types, memory_write, icon)
                    VALUES (?,?,?,?,?,?, ARRAY(SELECT jsonb_array_elements_text(?::jsonb)), ?, ?) RETURNING id""")
                    .param(ws).param(owner).param(sp.name()).param(sp.description()).param(sp.category()).param(sp.status())
                    .param(Jsons.jsonb(memTypes)).param(sp.memoryWrite()).param(icon).query(Long.class).single();
            long vid = jdbc.sql("""
                    INSERT INTO prompt_versions (prompt_id, version_number, system_instructions, user_template, variables, output_format, output_schema, change_note, created_by)
                    VALUES (?, 1, ?, ?, ?::jsonb, ?, ?::json, ?, ?) RETURNING id""")
                    .param(pid).param(sp.systemInstructions()).param(sp.userTemplate()).param(Jsons.write(sp.variables()))
                    .param(sp.outputFormat()).param(sp.outputSchema() == null ? null : Jsons.write(sp.outputSchema()))
                    .param("Sample prompt from " + sp.file()).param(owner).query(Long.class).single();
            jdbc.sql("UPDATE prompts SET current_version_id = ? WHERE id = ?").param(vid).param(pid).update();
            added++;
        }
        if (added > 0) log.info("Added {} sample prompts (synthetic data)", added);
    }

    /** A fictional payslip used by the README walkthrough and tests. */
    public static final String SAMPLE_PAYSLIP = """
            SYNTHETIC PAYSLIP (demo data, not a real person)
            Employee Name: Meera Iyer
            Employer Name: Lotus Analytics Pvt Ltd (fictional)
            Financial Year: 2024-25
            Gross Salary: 1850000
            Total Deductions: 212000
            Net Salary: 1638000
            Currency: INR
            Document Source: synthetic-payslip-0042
            """;
}
