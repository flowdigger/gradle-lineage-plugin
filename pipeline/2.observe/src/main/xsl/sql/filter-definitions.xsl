<?xml version="1.0" encoding="UTF-8"?>
<xsl:stylesheet version="3.0"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                exclude-result-prefixes="xs">
    <xsl:output method="xml" indent="yes"/>
    <xsl:mode on-no-match="shallow-copy"/>
    <xsl:param name="selection-uri" as="xs:string" required="yes"/>
    <xsl:param name="source-root-uri" as="xs:string" required="yes"/>
    <xsl:param name="source-key" as="xs:string" required="yes"/>
    <xsl:param name="strip-observation-indentation" as="xs:string" select="'false'"/>
    <xsl:key name="discarded" match="discard" use="concat(@path, '|', @ordinal)"/>
    <xsl:variable name="selection" select="doc($selection-uri)"/>

    <xsl:template match="text()[not(normalize-space())]
            [parent::lineage or parent::package or parent::procedure or parent::view
             or parent::insert or parent::update or parent::merge or parent::delete]">
        <xsl:if test="$strip-observation-indentation ne 'true'">
            <xsl:copy/>
        </xsl:if>
    </xsl:template>

    <xsl:template match="procedure | view">
        <xsl:variable name="uri" select="string(base-uri(.))"/>
        <xsl:if test="not(starts-with($uri, $source-root-uri))">
            <xsl:sequence select="error(QName('urn:lineage:sql-selection', 'invalid-uri'),
                    concat('SQL observation outside source root: ', $uri))"/>
        </xsl:if>
        <xsl:variable name="path" select="concat(encode-for-uri($source-key), '/', substring-after($uri, $source-root-uri))"/>
        <xsl:variable name="ordinal" select="count(preceding::*[self::procedure or self::view] |
                                                   ancestor::*[self::procedure or self::view]) + 1"/>
        <xsl:if test="empty(key('discarded', concat($path, '|', $ordinal), $selection))">
            <xsl:next-match/>
        </xsl:if>
    </xsl:template>
</xsl:stylesheet>
