package com.sideproject.stockledger.controller;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.sideproject.stockledger.TestcontainersConfig;

/** spec 第 3 節「首頁」、7.3-5：有設展示帳號時，首頁顯示它的帳密，而且密碼要被跳脫。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
@TestPropertySource(properties = { "app.demo.username=demo", "app.demo.password=a<b&\"c" })
class LandingDemoTest {

	@Autowired
	private MockMvc mvc;

	@Test
	void landingShowsDemo() throws Exception {
		mvc.perform(get("/"))
			.andExpect(content().string(containsString("展示帳號")))
			.andExpect(content().string(containsString(">demo<")));
	}

	@Test
	void demoPasswordIsEscaped() throws Exception {
		mvc.perform(get("/"))
			.andExpect(content().string(containsString("a&lt;b&amp;&quot;c")))
			.andExpect(content().string(not(containsString("a<b&\"c"))));
	}

}
