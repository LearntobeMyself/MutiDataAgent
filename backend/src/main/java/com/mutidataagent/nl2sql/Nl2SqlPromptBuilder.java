package com.mutidataagent.nl2sql;

public final class Nl2SqlPromptBuilder {

    public String build(String schema, String question) {
        return build(schema, question, false);
    }

    public String build(String schema, String question, boolean postgresql) {
        String engine = postgresql
                ? """
                You convert a natural-language question into one PostgreSQL query.
                Write each table as Schema.Table, for example Sales.Customer. Do not add quotes or backticks."""
                : "You convert a natural-language question into one MySQL query.";
        return """
                %s

                Use ONLY the following schema. Do not invent tables or columns.
                %s
                Rules:
                - Output SQL only. No markdown, no comments, no explanation.
                - Generate exactly one statement.
                - Use SELECT or WITH only.
                - When the question asks for a rank or 名次, use RANK(), DENSE_RANK(), or ROW_NUMBER() with OVER.
                - JOIN only the tables listed above, using the listed relations.
                - Do not generate INSERT, UPDATE, DELETE, DROP, ALTER, or TRUNCATE.
                - A performer, band, or customer name goes on that entity's name column. Use Composer only when the question says 作曲, composer, or written by.
                - A count of an entity (多少, 几, 一共) uses COUNT of that entity. Do not add a name, title, or company filter unless the question gives one.
                - When the question asks for a GLOBAL total (总数, 总共, 合计, 一共, 总计, total, in total, altogether) of an entity or metric, return ONE aggregate value: COUNT/SUM without GROUP BY on another dimension. Example: 所有艺术家的专辑总数 -> SELECT COUNT(*) FROM Album (or COUNT(AlbumId)), NOT per-artist rows.
                - When the question asks for a metric broken down per entity (各, 每个, 分别, per, by each) without naming one entity, return the entity identity and aggregate the metric per entity. Join the entity table and GROUP BY its primary key and display name.
                - When the question asks WHO or WHICH one (谁, 哪位, 哪一位, 哪个, who, which) about a superlative or a ranking, the SELECT must also return the entity's display name (Artist.Name, Album.Title, FirstName/LastName) next to the metric, e.g. SELECT Artist.Name, COUNT(*) AS c FROM Artist JOIN Album ON Album.ArtistId = Artist.ArtistId GROUP BY Artist.ArtistId, Artist.Name ORDER BY c DESC LIMIT 1. Never answer an identity question with an aggregate alone.
                - Never return an unaggregated metric column with LIMIT as a substitute for the requested statistic.
                - Never ask the user to sum rows; the SQL must produce the number the question asks for.

                Question:
                %s
                """.formatted(engine, schema, question);
    }
}
