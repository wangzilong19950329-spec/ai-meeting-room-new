package com.aimeeting.room.service.batchsearch;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The router writes formulas over its own input names; the program evaluates them and nothing else. */
class PlanFormulaTest {

    private static double eval(String formula, Map<String, Double> values) {
        return PlanFormula.parse(formula, values.keySet()).evaluate(values);
    }

    @Test
    void evaluatesTheArithmeticTheRouterWrites() {
        assertEquals(81.0, eval("(b-a)*100", Map.of("a", 2.07, "b", 2.88)), 1e-9);
        assertEquals(7.0, eval("a+b*c", Map.of("a", 1.0, "b", 2.0, "c", 3.0)), 1e-12);
        assertEquals(-18.0683504, eval("(c/m-1)*100", Map.of("c", 3606.41, "m", 4401.73)), 1e-6);
        assertEquals(-34.0, eval("((n2-r2)-(n1-r1))*100", Map.of("n1", 4.0, "r1", 1.5, "n2", 4.2, "r2", 2.04)), 1e-9);
        assertEquals(2.0, eval("(a-b)/3", Map.of("a", 10.0, "b", 4.0)), 1e-12);
    }

    @Test
    void powerBindsTighterThanUnaryMinusAndAcceptsCaret() {
        assertEquals(-4.0, eval("-a**2", Map.of("a", 2.0)), 1e-12);
        assertEquals(0.5, eval("a**-1", Map.of("a", 2.0)), 1e-12);
        assertEquals(9.0, eval("a^2", Map.of("a", 3.0)), 1e-12);
        assertEquals(512.0, eval("a**b**c", Map.of("a", 2.0, "b", 3.0, "c", 2.0)), 1e-9);
    }

    @Test
    void evaluatesTheFiveYearFiveYearForwardFormula() {
        // meeting 106 question 629 as the router wrote it, on the 2026-12-01 Treasury curves
        String formula = "((((1+(g-h)/100)**10/(1+(e-f)/100)**5)**(1/5)-1)-(((1+(c-d)/100)**10/(1+(a-b)/100)**5)**(1/5)-1))*10000";
        Map<String, Double> v = Map.of("a", 4.09, "b", 1.64, "c", 4.47, "d", 2.07, "e", 4.89, "f", 2.69, "g", 4.96, "h", 2.88);
        double be5a = (4.09 - 1.64) / 100, be10a = (4.47 - 2.07) / 100, be5b = (4.89 - 2.69) / 100, be10b = (4.96 - 2.88) / 100;
        double fwdA = Math.pow(Math.pow(1 + be10a, 10) / Math.pow(1 + be5a, 5), 0.2) - 1;
        double fwdB = Math.pow(Math.pow(1 + be10b, 10) / Math.pow(1 + be5b, 5), 0.2) - 1;
        assertEquals((fwdB - fwdA) * 10000, eval(formula, v), 1e-9);
    }

    @Test
    void rejectsAnythingButNumbersInputNamesAndArithmetic() {
        Set<String> names = Set.of("a", "b");
        for (String bad : new String[]{"a+x", "abs(a)", "a+", "", "  ", "a b", "__import__('os')", "a;b", "1e999*a", "a//b", "a%b"}) {
            assertThrows(PlanException.class, () -> PlanFormula.parse(bad, names), bad);
        }
    }

    @Test
    void divisionByZeroIsAFailureNotInfinity() {
        PlanFormula f = PlanFormula.parse("a/b", Set.of("a", "b"));
        assertThrows(PlanException.class, () -> f.evaluate(Map.of("a", 1.0, "b", 0.0)));
    }
}
