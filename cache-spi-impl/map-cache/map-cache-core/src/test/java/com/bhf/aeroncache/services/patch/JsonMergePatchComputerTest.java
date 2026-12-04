package com.bhf.aeroncache.services.patch;

import com.bhf.aeroncache.services.patch.MergePatchResult.Kind;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

@DisplayName("JsonMergePatchComputer")
class JsonMergePatchComputerTest {

    private final JsonMergePatchComputer computer = new JsonMergePatchComputer();

    @Test
    @DisplayName("delegates to JsonMergePatch and returns the computed delta")
    void returnsDelta() {
        var result = computer.computeMergePatch("{\"a\":1,\"b\":2}", "{\"a\":1,\"b\":3}");

        assertEquals(Kind.DELTA, result.kind());
        assertEquals("{\"b\":3}", result.delta());
    }
}
