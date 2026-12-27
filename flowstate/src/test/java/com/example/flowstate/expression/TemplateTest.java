package com.example.flowstate.expression;

import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class TemplateTest {

	private static final Map<String, Object> DATA = Map.of("trigger", Map.of("body", Map.of(
			"email", "a@b.com", "name", " Ada ", "count", 3, "tags", List.of("x", "y"),
			"odd key", "v", "trick", "{{trigger.body.email}}")));

	@Test
	void aLoneExpressionKeepsItsType() {
		assertThat(render("{{trigger.body.count}}")).isEqualTo(3);
		assertThat(render("{{ trigger.body.tags }}")).isEqualTo(List.of("x", "y"));
	}

	@Test
	void expressionsInsideTextBecomeText() {
		assertThat(render("to {{trigger.body.email}}: {{trigger.body.count}} {{trigger.body.tags}}"))
				.isEqualTo("to a@b.com: 3 [\"x\",\"y\"]");
	}

	@ParameterizedTest
	@CsvSource(delimiter = ';', value = {
			"{{upper(trigger.body.email)}} ; A@B.COM",
			"{{lower('ABC')}} ; abc",
			"{{trim(trigger.body.name)}} ; Ada",
			"{{length(trigger.body.tags)}} ; 2",
			"{{join(trigger.body.tags, '+')}} ; x+y",
			"{{trigger.body.tags[1]}} ; y",
			"{{trigger.body['odd key']}} ; v",
			"{{default(trigger.body.missing, 'none')}} ; none",
			"{{exists(trigger.body.missing)}} ; false",
			"{{equals(trigger.body.count, 3.0)}} ; true",
			"{{equals(trigger.body.count, '3')}} ; false",
			"{{greaterThan(trigger.body.count, 2)}} ; true",
			"{{lessThan(trigger.body.count, 2)}} ; false",
			"{{contains(trigger.body.tags, 'x')}} ; true",
			"{{contains(trigger.body.email, '@')}} ; true",
			"{{and(true, not(false))}} ; true",
			"{{or(false, false)}} ; false" })
	void functions(String template, String expected) {
		assertThat(String.valueOf(render(template))).isEqualTo(expected);
	}

	@Test
	void dataIsNeverReadAsAnExpression() {
		assertThat(render("{{trigger.body.trick}}")).isEqualTo("{{trigger.body.email}}");
	}

	@Test
	void whatIsNotThereIsAnErrorRatherThanEmpty() {
		assertThatThrownBy(() -> render("{{trigger.body.emial}}")).hasMessageContaining("trigger.body.emial");
	}

	@ParameterizedTest
	@ValueSource(strings = { "{{trigger.body", "{{}}", "{{a b}}", "{{system('ls')}}", "{{upper()}}",
			"{{trigger.body.getClass()}}", "{{T(java.lang.Runtime)}}", "{{'open}}" })
	void anythingElseIsRefusedBeforeItRuns(String template) {
		assertThatThrownBy(() -> Template.parse(template)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void reportsWhichPathsItReads() {
		assertThat(Template.parse("{{upper(steps.a.x)}} {{secret.KEY}}").paths())
				.containsExactly(List.of("steps", "a", "x"), List.of("secret", "KEY"));
	}

	private static Object render(String template) {
		return Template.parse(template).render(DATA::get);
	}

	@Test
	void linesPutsOneFieldOfEachItemOnItsOwnLine() {
		var data = Map.<String, Object>of("steps",
				Map.of("list", List.of(Map.of("line", Map.of("text", "a")), Map.of("line", Map.of("text", 2)))));

		assertThat(Template.parse("{{lines(steps.list, 'line.text')}}").render(data::get)).isEqualTo("a\n2");
		assertThatIllegalArgumentException()
				.isThrownBy(() -> Template.parse("{{lines(steps.list, 'line.nope')}}").render(data::get));
		assertThatIllegalArgumentException()
				.isThrownBy(() -> Template.parse("{{lines(steps, 'a')}}").render(data::get));
	}
}
