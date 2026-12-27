package com.mutidataagent.nl2sql;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A performer or band name belongs on the artist name column.
 * Binding it to Composer answers a different question and must not be executed.
 */
public final class PerformerBinding {

    private static final Pattern COMPOSER_PREDICATE = Pattern.compile(
            "(?i)(?<![\\w`])Composer(?![\\w`])\\s*(?:=|LIKE|IN)(?![A-Za-z0-9_])");
    private static final Pattern COMPOSER_VALUE = Pattern.compile(
            "(?i)(?<![\\w`])Composer(?![\\w`])\\s*(?:=|LIKE|IN)\\s*\\(?\\s*'%?([^'%]+)%?'\\s*\\)?");
    private static final Pattern COMPOSER_QUESTION = Pattern.compile(
            "作曲|composer|written by|wrote", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRACK_OR_ALBUM = Pattern.compile("(?i)\\b(?:Track|Album)\\b");
    private static final Pattern ARTIST_JOIN = Pattern.compile("(?i)\\bJOIN\\s+[`\"]?Artist\\b");
    private static final Pattern ALBUM_TABLE = Pattern.compile("(?i)\\bAlbum\\b");
    private static final Pattern WHERE = Pattern.compile("(?i)\\bWHERE\\b");

    private PerformerBinding() {
    }

    public static boolean misbinds(String question, String sql) {
        if (question == null || sql == null || sql.isBlank()) {
            return false;
        }
        if (COMPOSER_QUESTION.matcher(question).find()) {
            return false;
        }
        return COMPOSER_PREDICATE.matcher(sql).find();
    }

    /**
     * Moves a performer name off Composer and onto Artist.Name, adding the album join when needed.
     * Returns the original SQL when that rewrite cannot be done safely.
     */
    public static String repair(String sql) {
        if (sql == null || sql.isBlank() || !TRACK_OR_ALBUM.matcher(sql).find()) {
            return sql;
        }
        Matcher values = COMPOSER_VALUE.matcher(sql);
        StringBuffer rewritten = new StringBuffer();
        boolean found = false;
        while (values.find()) {
            found = true;
            String name = values.group(1).replace("'", "''");
            values.appendReplacement(rewritten, Matcher.quoteReplacement("Artist.Name = '" + name + "'"));
        }
        if (!found) {
            return sql;
        }
        values.appendTail(rewritten);
        return ensureArtistJoin(rewritten.toString());
    }

    private static String ensureArtistJoin(String sql) {
        if (ARTIST_JOIN.matcher(sql).find()) {
            return sql;
        }
        String joins = ALBUM_TABLE.matcher(sql).find()
                ? " JOIN Artist ON Album.ArtistId = Artist.ArtistId"
                : " JOIN Album ON Track.AlbumId = Album.AlbumId JOIN Artist ON Album.ArtistId = Artist.ArtistId";
        Matcher where = WHERE.matcher(sql);
        if (where.find()) {
            return sql.substring(0, where.start()) + joins + " " + sql.substring(where.start());
        }
        return sql + joins;
    }
}
