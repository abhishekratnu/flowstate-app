package com.example.flowstate.api;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** Every page is the same file; the script in it reads the address. */
@Controller
class PageController {

	@GetMapping({ "/", "/workflows/{id}", "/runs", "/runs/{id}", "/templates", "/connections" })
	String page() {
		return "forward:/index.html";
	}
}
