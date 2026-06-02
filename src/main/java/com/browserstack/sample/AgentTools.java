package com.browserstack.sample;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Random;

/**
 * Mock tools that the Spring AI agent can call.
 * The LLM sees the @Tool descriptions and decides which tools to invoke.
 */
public class AgentTools {

    private static final Random random = new Random();

    @Tool(description = "Get the current date and time. Use this when the user asks about the current time, date, or day.")
    public String getCurrentDateTime() {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss (EEEE)"));
    }

    @Tool(description = "Get the current weather for a given city. Returns temperature, conditions, and humidity.")
    public String getWeather(
            @ToolParam(description = "City name, e.g. 'San Francisco' or 'London'") String city) {
        // Mock weather data
        String[] conditions = {"Sunny", "Partly Cloudy", "Cloudy", "Rainy", "Windy", "Snowy", "Foggy"};
        int temp = 15 + random.nextInt(25); // 15-39 C
        int humidity = 30 + random.nextInt(50); // 30-79%
        String condition = conditions[random.nextInt(conditions.length)];
        return String.format("Weather in %s: %d°C, %s, Humidity: %d%%", city, temp, condition, humidity);
    }

    @Tool(description = "Evaluate a mathematical expression. Supports +, -, *, /, parentheses, and common functions like sqrt, pow. Examples: '2 + 3 * 4', 'sqrt(144)', 'pow(2, 10)'")
    public String calculate(
            @ToolParam(description = "The math expression to evaluate, e.g. '(2 + 3) * 4'") String expression) {
        try {
            // Simple expression evaluator for basic arithmetic
            double result = evaluateExpression(expression);
            if (result == Math.floor(result) && !Double.isInfinite(result)) {
                return expression + " = " + (long) result;
            }
            return expression + " = " + String.format("%.6f", result);
        } catch (Exception e) {
            return "Error evaluating '" + expression + "': " + e.getMessage();
        }
    }

    @Tool(description = "Search the web for information about a topic. Returns relevant search results with titles and snippets.")
    public String searchWeb(
            @ToolParam(description = "The search query") String query) {
        // Mock search results
        return String.format(
            "Search results for '%s':\n" +
            "1. [Wikipedia] %s - Overview and key facts about this topic. " +
            "Provides comprehensive information from multiple sources.\n" +
            "2. [Encyclopedia] Detailed article about %s covering history, " +
            "current state, and future outlook.\n" +
            "3. [News] Latest developments related to %s with expert analysis and commentary.",
            query, capitalize(query), query.toLowerCase(), query.toLowerCase()
        );
    }

    @Tool(description = "Convert between units of measurement. Supports length (km/miles/meters/feet), weight (kg/lbs), and temperature (C/F/K).")
    public String convertUnits(
            @ToolParam(description = "The numeric value to convert") double value,
            @ToolParam(description = "Source unit, e.g. 'km', 'miles', 'kg', 'lbs', 'C', 'F', 'K'") String fromUnit,
            @ToolParam(description = "Target unit, e.g. 'km', 'miles', 'kg', 'lbs', 'C', 'F', 'K'") String toUnit) {
        double result;
        String from = fromUnit.toLowerCase().trim();
        String to = toUnit.toLowerCase().trim();

        try {
            result = switch (from + "->" + to) {
                case "km->miles" -> value * 0.621371;
                case "miles->km" -> value * 1.60934;
                case "m->feet", "meters->feet" -> value * 3.28084;
                case "feet->m", "feet->meters" -> value * 0.3048;
                case "kg->lbs" -> value * 2.20462;
                case "lbs->kg" -> value * 0.453592;
                case "c->f" -> value * 9.0 / 5.0 + 32;
                case "f->c" -> (value - 32) * 5.0 / 9.0;
                case "c->k" -> value + 273.15;
                case "k->c" -> value - 273.15;
                case "f->k" -> (value - 32) * 5.0 / 9.0 + 273.15;
                case "k->f" -> (value - 273.15) * 9.0 / 5.0 + 32;
                default -> throw new IllegalArgumentException("Unsupported conversion: " + from + " to " + to);
            };
            return String.format("%.2f %s = %.2f %s", value, fromUnit, result, toUnit);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    // --- Simple expression evaluator ---

    private double evaluateExpression(String expr) {
        expr = expr.trim();
        // Handle functions
        if (expr.startsWith("sqrt(") && expr.endsWith(")")) {
            return Math.sqrt(evaluateExpression(expr.substring(5, expr.length() - 1)));
        }
        if (expr.startsWith("pow(") && expr.endsWith(")")) {
            String inner = expr.substring(4, expr.length() - 1);
            int comma = findComma(inner);
            double base = evaluateExpression(inner.substring(0, comma));
            double exp = evaluateExpression(inner.substring(comma + 1));
            return Math.pow(base, exp);
        }
        if (expr.startsWith("abs(") && expr.endsWith(")")) {
            return Math.abs(evaluateExpression(expr.substring(4, expr.length() - 1)));
        }

        // Find lowest-precedence operator (+ or -) outside parentheses
        int depth = 0;
        int lastPlus = -1, lastMinus = -1;
        for (int i = expr.length() - 1; i >= 0; i--) {
            char c = expr.charAt(i);
            if (c == ')') depth++;
            else if (c == '(') depth--;
            else if (depth == 0) {
                if (c == '+' && i > 0) { lastPlus = i; break; }
                if (c == '-' && i > 0) { lastMinus = i; break; }
            }
        }
        if (lastPlus > 0) {
            return evaluateExpression(expr.substring(0, lastPlus))
                + evaluateExpression(expr.substring(lastPlus + 1));
        }
        if (lastMinus > 0) {
            return evaluateExpression(expr.substring(0, lastMinus))
                - evaluateExpression(expr.substring(lastMinus + 1));
        }

        // Find * or /
        depth = 0;
        int lastMul = -1, lastDiv = -1;
        for (int i = expr.length() - 1; i >= 0; i--) {
            char c = expr.charAt(i);
            if (c == ')') depth++;
            else if (c == '(') depth--;
            else if (depth == 0) {
                if (c == '*') { lastMul = i; break; }
                if (c == '/') { lastDiv = i; break; }
            }
        }
        if (lastMul > 0) {
            return evaluateExpression(expr.substring(0, lastMul))
                * evaluateExpression(expr.substring(lastMul + 1));
        }
        if (lastDiv > 0) {
            return evaluateExpression(expr.substring(0, lastDiv))
                / evaluateExpression(expr.substring(lastDiv + 1));
        }

        // Strip parentheses
        if (expr.startsWith("(") && expr.endsWith(")")) {
            return evaluateExpression(expr.substring(1, expr.length() - 1));
        }

        return Double.parseDouble(expr);
    }

    private int findComma(String s) {
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (c == ',' && depth == 0) return i;
        }
        return -1;
    }

    private static String capitalize(String s) {
        if (s == null || s.isEmpty()) return s;
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
