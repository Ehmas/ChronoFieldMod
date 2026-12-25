package com.chronofield;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Two recipes with the same grid leave one of their items impossible to craft. */
class RecipeConflictTest {
    @Test
    void everyRecipeHasItsOwnGrid() throws IOException {
        List<Path> files;
        try (var list = Files.list(Path.of("src/main/resources/data/chronofield/recipe"))) {
            files = list.filter(file -> file.toString().endsWith(".json")).toList();
        }
        assertTrue(files.size() > 20, "recipes not found");
        Map<String, Path> seen = new HashMap<>();
        for (Path file : files) {
            String grid = grid(JsonParser.parseString(Files.readString(file)).getAsJsonObject());
            Path other = seen.put(grid, file);
            assertNull(other, () -> file.getFileName() + " has the same grid as " + other.getFileName());
        }
    }

    private static String grid(JsonObject recipe) {
        List<String> cells = new ArrayList<>();
        if (!recipe.has("pattern")) {
            recipe.getAsJsonArray("ingredients").forEach(item -> cells.add(item.toString()));
            cells.sort(null);
            return "shapeless " + cells;
        }
        JsonArray rows = recipe.getAsJsonArray("pattern");
        JsonObject key = recipe.getAsJsonObject("key");
        rows.forEach(row -> {
            for (char symbol : row.getAsString().toCharArray()) {
                cells.add(symbol == ' ' ? "-" : key.get(String.valueOf(symbol)).toString());
            }
            cells.add("/");
        });
        return cells.toString();
    }
}
