<?xml version="1.0" encoding="UTF-8"?>
<xsl:stylesheet version="3.0"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                xmlns:f="urn:uniform-direct-flow"
                exclude-result-prefixes="xs f">
    <xsl:output method="xml" indent="yes"/>
    <xsl:strip-space elements="*"/>

    <xsl:function name="f:qualified" as="xs:string">
        <xsl:param name="schema" as="xs:string"/>
        <xsl:param name="object" as="xs:string?"/>
        <xsl:sequence select="concat($schema, '.', lower-case(normalize-space($object)))"/>
    </xsl:function>

    <xsl:template match="/lineage">
        <xsl:if test="exists((.//procedure | view)[not(normalize-space((@schema, ancestor::lineage/@schema)[1]))])">
            <xsl:sequence select="error(QName('urn:uniform-direct-flow', 'missing-schema'),
                    concat('SQL observation has no schema: ', base-uri(.)))"/>
        </xsl:if>
        <xsl:variable name="artifact" select="string-join((@source-set[. ne ''], (@source, base-uri(.))[1]), ':')"/>
        <direct-flows language="sql" artifact="{$artifact}">
            <xsl:copy-of select="@schema"/>
            <xsl:for-each select=".//procedure">
                <xsl:variable name="schema" select="lower-case(normalize-space((@schema, ancestor::lineage/@schema)[1]))" as="xs:string"/>
                <xsl:variable name="procedure" select="normalize-space(@name)"/>
                <xsl:for-each select="insert | update | merge | delete">
                    <xsl:variable name="operation" select="local-name()"/>
                    <xsl:variable name="target" select="normalize-space(./to[1]/@name)"/>
                    <xsl:variable name="line" select="string(@line)"/>
                    <xsl:for-each select="from/@name[normalize-space(.) ne '' and lower-case(normalize-space(.)) ne 'dual']">
                        <xsl:variable name="source" select="normalize-space(.)"/>
                        <xsl:if test="$target ne ''">
                            <direct-flow id="{string-join(('sql', $schema, $procedure, $operation, $source, $target), '|')}"
                                         source="{f:qualified($schema, $source)}"
                                         target="{f:qualified($schema, $target)}"
                                         schema="{$schema}" language="sql" operation="{$operation}"
                                         derivation-rule="sql.statement.read-write" resolution-status="PROVEN"
                                         procedure="{$procedure}">
                                <evidence ref="{concat($artifact, '#', $procedure, '|', $operation,
                                        '|', $source, '|', $target, if ($line ne '') then concat('|L', $line) else '')}"/>
                            </direct-flow>
                        </xsl:if>
                    </xsl:for-each>
                </xsl:for-each>
            </xsl:for-each>
            <xsl:for-each select="view">
                <xsl:variable name="schema" select="lower-case(normalize-space((@schema, ancestor::lineage/@schema)[1]))" as="xs:string"/>
                <xsl:variable name="target" select="normalize-space(@name)"/>
                <xsl:variable name="line" select="string(@line)"/>
                <xsl:for-each select="from/@name[normalize-space(.) ne '' and lower-case(normalize-space(.)) ne 'dual']">
                    <xsl:variable name="source" select="normalize-space(.)"/>
                    <xsl:if test="$target ne ''">
                        <direct-flow id="{string-join(('sql', $schema, $target, 'view', $source, $target), '|')}"
                                     source="{f:qualified($schema, $source)}"
                                     target="{f:qualified($schema, $target)}"
                                     schema="{$schema}" language="sql" operation="view"
                                     derivation-rule="sql.view.read" resolution-status="PROVEN">
                            <evidence ref="{concat($artifact, '#', $target, '|view|', $source,
                                    if ($line ne '') then concat('|L', $line) else '')}"/>
                        </direct-flow>
                    </xsl:if>
                </xsl:for-each>
            </xsl:for-each>
        </direct-flows>
    </xsl:template>
</xsl:stylesheet>
