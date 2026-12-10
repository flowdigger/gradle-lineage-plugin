<?xml version="1.0" encoding="UTF-8"?>
<xsl:stylesheet version="3.0"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                xmlns:f="urn:lineage:sql-selection"
                exclude-result-prefixes="xs f">
    <xsl:output method="xml" indent="yes"/>
    <xsl:strip-space elements="*"/>
    <xsl:mode name="compare" on-no-match="shallow-copy"/>
    <xsl:template match="@line | @column" mode="compare"/>

    <xsl:param name="input-uri" as="xs:string" required="yes"/>
    <xsl:param name="root-uri" as="xs:string" required="yes"/>

    <xsl:function name="f:relative" as="xs:string">
        <xsl:param name="node" as="element()"/>
        <xsl:variable name="uri" select="string(base-uri($node))"/>
        <xsl:if test="not(starts-with($uri, $root-uri))">
            <xsl:sequence select="error(QName('urn:lineage:sql-selection', 'invalid-uri'),
                    concat('SQL observation outside selection root: ', $uri))"/>
        </xsl:if>
        <xsl:sequence select="substring-after($uri, $root-uri)"/>
    </xsl:function>

    <xsl:function name="f:ordinal" as="xs:integer">
        <xsl:param name="node" as="element()"/>
        <xsl:sequence select="count($node/preceding::*[self::procedure or self::view] |
                                    $node/ancestor::*[self::procedure or self::view]) + 1"/>
    </xsl:function>

    <xsl:function name="f:comparable" as="element()">
        <xsl:param name="node" as="element()"/>
        <xsl:apply-templates select="$node" mode="compare"/>
    </xsl:function>

    <xsl:template name="discard">
        <xsl:param name="candidates" as="element()+"/>
        <xsl:param name="key" as="xs:string"/>
        <xsl:param name="reason" as="xs:string" select="''"/>
        <xsl:variable name="winner" select="$candidates[last()]"/>
        <xsl:for-each select="$candidates[position() lt last()]">
            <xsl:if test="$reason ne '' or not(deep-equal(f:comparable(.), f:comparable($winner)))">
                <xsl:message select="concat('WARNING: Conflicting SQL definition ', $key, $reason,
                        '; keeping ', f:relative($winner), '#', f:ordinal($winner),
                        '; ignoring ', f:relative(.), '#', f:ordinal(.))"/>
            </xsl:if>
            <discard path="{f:relative(.)}" ordinal="{f:ordinal(.)}"/>
        </xsl:for-each>
    </xsl:template>

    <xsl:template match="/">
        <xsl:variable name="docs" as="element(lineage)*">
            <xsl:perform-sort select="collection($input-uri)/lineage">
                <xsl:sort select="f:relative(.)" collation="http://www.w3.org/2005/xpath-functions/collation/codepoint"/>
            </xsl:perform-sort>
        </xsl:variable>
        <selection>
            <xsl:for-each-group select="$docs ! (.//procedure | view)"
                    group-by="string-join((lower-case(normalize-space((@schema, ancestor::lineage/@schema)[1])),
                                           local-name(), lower-case(@name)), '|')">
                <xsl:variable name="key" select="current-grouping-key()"/>
                <xsl:variable name="group" select="current-group()"/>
                <xsl:choose>
                    <xsl:when test="exists($group[@signature]) and exists($group[not(@signature)])">
                        <xsl:variable name="winner-path" select="f:relative($group[last()])"/>
                        <xsl:variable name="signed" select="exists($group[last()]/@signature)"/>
                        <xsl:variable name="retained" select="$group[f:relative(.) = $winner-path][exists(@signature) = $signed]"/>
                        <xsl:for-each select="$group except $retained">
                            <xsl:message select="concat('WARNING: Conflicting SQL definition ', $key,
                                    ' (missing signature); keeping ', $winner-path, '#', f:ordinal($group[last()]),
                                    '; ignoring ', f:relative(.), '#', f:ordinal(.))"/>
                            <discard path="{f:relative(.)}" ordinal="{f:ordinal(.)}"/>
                        </xsl:for-each>
                        <xsl:for-each-group select="$retained" group-by="string(@signature)">
                            <xsl:call-template name="discard">
                                <xsl:with-param name="candidates" select="current-group()"/>
                                <xsl:with-param name="key" select="$key"/>
                            </xsl:call-template>
                        </xsl:for-each-group>
                    </xsl:when>
                    <xsl:otherwise>
                        <xsl:for-each-group select="$group" group-by="string(@signature)">
                            <xsl:call-template name="discard">
                                <xsl:with-param name="candidates" select="current-group()"/>
                                <xsl:with-param name="key" select="concat($key,
                                        if (current-grouping-key() ne '') then concat(' signature ', current-grouping-key()) else '')"/>
                            </xsl:call-template>
                        </xsl:for-each-group>
                    </xsl:otherwise>
                </xsl:choose>
            </xsl:for-each-group>
        </selection>
    </xsl:template>
</xsl:stylesheet>
