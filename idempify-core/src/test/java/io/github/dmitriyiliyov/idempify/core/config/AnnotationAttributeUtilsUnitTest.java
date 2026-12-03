package io.github.dmitriyiliyov.idempify.core.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.type.AnnotationMetadata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AnnotationAttributeUtilsUnitTest {

    private static final String ANNOTATION = Deprecated.class.getName();

    @Test
    @DisplayName("UT findAttribute() when the annotation is absent should answer null")
    void findAttribute_whenAnnotationIsAbsent_shouldAnswerNull() {
        // given
        AnnotationMetadata metadata = AnnotationMetadata.introspect(NotAnnotated.class);

        // when
        Object result = AnnotationAttributeUtils.findAttribute(ANNOTATION, "since", metadata);

        // then
        assertThat(result).isNull();
    }

    @Test
    @DisplayName("UT getAttribute() when the annotation is absent should throw IllegalStateException naming it")
    void getAttribute_whenAnnotationIsAbsent_shouldThrowIllegalStateExceptionNamingIt() {
        // given
        AnnotationMetadata metadata = AnnotationMetadata.introspect(NotAnnotated.class);

        // when / then
        assertThatThrownBy(() -> AnnotationAttributeUtils.getAttribute(ANNOTATION, "since", metadata))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(ANNOTATION);
    }

    private static class NotAnnotated { }
}
