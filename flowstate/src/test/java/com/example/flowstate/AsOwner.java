package com.example.flowstate;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import com.example.flowstate.user.CurrentUser;

/** What a test does on its own thread, outside any request, it does as the owner. */
public class AsOwner implements BeforeEachCallback, AfterEachCallback {

	@Override
	public void beforeEach(ExtensionContext context) {
		SpringExtension.getApplicationContext(context).getBean(CurrentUser.class).actAsOwner();
	}

	@Override
	public void afterEach(ExtensionContext context) {
		CurrentUser.stopActing();
	}
}
