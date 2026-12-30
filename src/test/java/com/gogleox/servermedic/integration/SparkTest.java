package com.gogleox.servermedic.integration;

import com.gogleox.servermedic.integration.Spark.State;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SparkTest {
    @Test
    void onlyTheTestedVersionWithItsCommandIsReady() {
        assertEquals(State.ABSENT, Spark.state(null, false));
        assertEquals(State.ABSENT, Spark.state(null, true));
        assertEquals(State.NO_COMMAND, Spark.state(Spark.TESTED, false));
        assertEquals(State.UNTESTED, Spark.state("1.10.42", true));
        assertEquals(State.READY, Spark.state(Spark.TESTED, true));
    }
}
