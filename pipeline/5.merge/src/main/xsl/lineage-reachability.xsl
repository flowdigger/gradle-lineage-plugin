<?xml version="1.0" encoding="UTF-8"?>
<!--
  Entry reachability closure (ADR-0016) over merged direct flows.

  Nodes are keyed by typed ref when present, else by legacy id. A routine node expands to the
  targets of the SQL flows it contains (routine-ref, or schema.procedure without systemId).
  Each entry is closed breadth-first; a closure that has not converged after max-rounds
  hops fails with fd:closure-budget.
-->
<xsl:stylesheet version="3.0"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                xmlns:map="http://www.w3.org/2005/xpath-functions/map"
                xmlns:r="urn:flowdigger:reachability"
                exclude-result-prefixes="xs map r">
    <xsl:output method="xml" indent="yes" encoding="utf-8"/>

    <xsl:param name="max-rounds-param" as="xs:anyAtomicType" select="1000"/>
    <xsl:variable name="max-rounds" as="xs:integer" select="xs:integer($max-rounds-param)"/>

    <xsl:function name="r:key" as="xs:string">
        <xsl:param name="ref" as="attribute()?"/>
        <xsl:param name="legacy" as="attribute()?"/>
        <xsl:sequence select="string(($ref[normalize-space(.) ne ''], $legacy)[1])"/>
    </xsl:function>

    <xsl:function name="r:kind" as="xs:string">
        <xsl:param name="key" as="xs:string"/>
        <xsl:sequence select="if (starts-with($key, 'urn:fd:')) then tokenize($key, ':')[3]
                else if (starts-with($key, 'entry|')) then 'entry'
                else if (matches($key, '^java\|[^|]+\|sink$')) then 'sink'
                else if (starts-with($key, 'java|') or starts-with($key, '__unresolved__') or starts-with($key, 'source|')) then 'java'
                else 'sql'"/>
    </xsl:function>

    <xsl:template match="/direct-flows-merged">
        <xsl:variable name="flows" select="direct-flow"/>
        <xsl:variable name="edges" as="map(xs:string, xs:string*)*">
            <xsl:for-each select="$flows">
                <xsl:sequence select="map { r:key(@source-ref, @source): r:key(@target-ref, @target) }"/>
                <xsl:variable name="routine" select="if (normalize-space(@routine-ref) ne '') then string(@routine-ref)
                        else if (@procedure and @schema) then concat(@schema, '.', @procedure) else ()"/>
                <xsl:if test="exists($routine) and @language = 'sql'">
                    <xsl:sequence select="map { $routine: r:key(@target-ref, @target) }"/>
                </xsl:if>
            </xsl:for-each>
        </xsl:variable>
        <xsl:variable name="adjacency" select="map:merge($edges, map { 'duplicates': 'combine' })"/>
        <xsl:variable name="names" select="map:merge(($flows ! (
                map { r:key(@source-ref, @source): string(@source) },
                map { r:key(@target-ref, @target): string(@target) })), map { 'duplicates': 'use-first' })"/>
        <xsl:variable name="entries" select="distinct-values($flows[@operation = 'entry'] ! r:key(@source-ref, @source))"/>
        <lineage-reachability max-rounds="{$max-rounds}">
            <xsl:for-each select="sort($entries)">
                <xsl:variable name="entry" select="."/>
                <xsl:iterate select="1 to $max-rounds">
                    <xsl:param name="seen" as="map(xs:string, xs:boolean)" select="map { $entry: true() }"/>
                    <xsl:param name="frontier" as="xs:string*" select="$entry"/>
                    <xsl:on-completion>
                        <xsl:sequence select="error(QName('urn:flowdigger:ref', 'fd:closure-budget'),
                                concat('Reachability closure for ', $entry, ' did not converge within max-rounds=', $max-rounds,
                                       ' (', count($frontier), ' nodes pending)'))"/>
                    </xsl:on-completion>
                    <xsl:variable name="next" select="distinct-values($frontier ! $adjacency(.))[not(map:contains($seen, .))]"/>
                    <xsl:choose>
                        <xsl:when test="empty($next)">
                            <xsl:break>
                                <entry key="{$entry}" name="{($names($entry), $entry)[1]}" rounds="{position()}">
                                    <xsl:for-each select="sort(map:keys($seen)[. ne $entry][r:kind(.) = ('table', 'view', 'column', 'routine', 'sql', 'sink')])">
                                        <reaches key="{.}" name="{($names(.), .)[1]}" kind="{r:kind(.)}"/>
                                    </xsl:for-each>
                                </entry>
                            </xsl:break>
                        </xsl:when>
                        <xsl:otherwise>
                            <xsl:next-iteration>
                                <xsl:with-param name="seen" select="map:merge(($seen, $next ! map { .: true() }))"/>
                                <xsl:with-param name="frontier" select="$next"/>
                            </xsl:next-iteration>
                        </xsl:otherwise>
                    </xsl:choose>
                </xsl:iterate>
            </xsl:for-each>
        </lineage-reachability>
    </xsl:template>
</xsl:stylesheet>
