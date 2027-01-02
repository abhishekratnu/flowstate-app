package com.example.flowstate.secret;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.example.flowstate.connection.Vault;
import com.example.flowstate.limits.LimitReached;
import com.example.flowstate.limits.Limits;
import com.example.flowstate.user.CurrentUser;
import com.example.flowstate.workflow.Validator;

/**
 * The secrets of whoever the work is for. Each user saves their own. The server's variables are read only for
 * the owner, who set them.
 */
@Component
public class UserSecrets {

	private static final Pattern NAME = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
	private static final int MAX_VALUE = 4096;

	private final JdbcClient jdbc;
	private final Vault vault;
	private final CurrentUser user;
	private final Limits limits;
	private final Environment environment;

	UserSecrets(JdbcClient jdbc, Vault vault, CurrentUser user, Limits limits, Environment environment) {
		this.jdbc = jdbc;
		this.vault = vault;
		this.user = user;
		this.limits = limits;
		this.environment = environment;
	}

	/** The names the signed-in user has saved. */
	public List<String> names() {
		return jdbc.sql("select name from user_secret where owner_id = ? order by name")
				.param(user.id()).query(String.class).list();
	}

	public void save(String name, String value) {
		if (name == null || !NAME.matcher(name).matches()) {
			throw new IllegalArgumentException(
					"a secret's name is capital letters, digits and '_', starting with a letter");
		}
		if (value == null || value.isBlank() || value.length() > MAX_VALUE) {
			throw new IllegalArgumentException("a secret needs a value of at most " + MAX_VALUE + " characters");
		}
		var owner = user.id();
		var names = names();
		if (!names.contains(name) && !limits.unlimited(owner) && names.size() >= limits.maxSecrets()) {
			throw new LimitReached("you can save at most " + limits.maxSecrets() + " secrets");
		}
		jdbc.sql("""
				insert into user_secret (owner_id, name, value) values (?, ?, ?)
				on conflict (owner_id, name) do update set value = excluded.value, saved_at = now()""")
				.params(owner, name, vault.lock(value.strip(), purpose(owner, name)))
				.update();
	}

	public boolean delete(String name) {
		return jdbc.sql("delete from user_secret where owner_id = ? and name = ?").params(user.id(), name)
				.update() == 1;
	}

	/** What {@code {{secret.NAME}}} reads. */
	public Optional<String> forExpression(String name) {
		return saved(name).or(() -> server(Validator.SECRET_PREFIX + name));
	}

	/** The secret a webhook is signed with, named by the workflow. */
	public Optional<String> signing(String name) {
		return saved(name).or(() -> server(name));
	}

	/** As the validator asks: by the name of a variable, whichever of the two it is. */
	public String variable(String name) {
		return (name.startsWith(Validator.SECRET_PREFIX)
				? forExpression(name.substring(Validator.SECRET_PREFIX.length()))
				: signing(name)).orElse(null);
	}

	private Optional<String> saved(String name) {
		var owner = user.find().orElse(null);
		if (owner == null || name == null) {
			return Optional.empty();
		}
		return jdbc.sql("select value from user_secret where owner_id = ? and name = ?")
				.params(owner, name)
				.query((row, n) -> row.getBytes(1))
				.optional()
				.map(locked -> vault.open(locked, purpose(owner, name)));
	}

	private Optional<String> server(String variable) {
		if (variable == null || !user.find().map(limits::isOwner).orElse(false)) {
			return Optional.empty();
		}
		return Optional.ofNullable(environment.getProperty(variable)).filter(StringUtils::hasText);
	}

	private static String purpose(long owner, String name) {
		return "secret:" + owner + ":" + name;
	}
}
