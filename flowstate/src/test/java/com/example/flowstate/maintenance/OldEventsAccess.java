package com.example.flowstate.maintenance;

import org.springframework.context.ApplicationContext;

/** Lets tests elsewhere run the clean-up now instead of in an hour. */
public final class OldEventsAccess {

	private OldEventsAccess() {
	}

	public static int delete(ApplicationContext context) {
		return context.getBean(OldEvents.class).delete();
	}
}
