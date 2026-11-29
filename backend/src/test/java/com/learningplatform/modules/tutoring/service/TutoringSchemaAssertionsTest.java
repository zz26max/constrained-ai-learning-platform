package com.learningplatform.modules.tutoring.service;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class TutoringSchemaAssertionsTest {
    @Test void conditionalNotDistinguishesCourseFromAssignmentScope(){
        var schema=Map.<String,Object>of("$ref","#/components/schemas/AiScopeRef");
        var objectId="00000000-0000-4000-8000-000000000001";
        var offering="00000000-0000-4000-8000-000000000002";
        assertThatCode(()->TutoringSchemaAssertions.check(schema,
                Map.of("scopeType","courseResource","objectId",objectId,"offeringId",offering),"$")).doesNotThrowAnyException();
        assertThatThrownBy(()->TutoringSchemaAssertions.check(schema,
                Map.of("scopeType","assignmentWork","objectId",objectId,"offeringId",offering),"$")).isInstanceOf(AssertionError.class);
    }
}
