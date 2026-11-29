package mayday

import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.annotation.DirtiesContext

/** A test of the domain services as Spring wires them, over the memory store and recording adapters. Each test gets a fresh context. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@SpringBootTest(classes = [ComponentTestConfig::class], webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = ["mayday.data-dir=none"])
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
annotation class ComponentTest
