<?xml version="1.0" encoding="utf-8"?>
<xsl:stylesheet version="3.0"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                xmlns:m="urn:merge-direct-flows"
                exclude-result-prefixes="xs m">
    <xsl:output method="xml" indent="yes" encoding="utf-8"/>
    <xsl:strip-space elements="*"/>

    <!-- Objects observed as view definitions are view endpoints wherever they are referenced. -->
    <xsl:variable name="view-refs" as="xs:string*"
                  select="distinct-values(/direct-flows-catalog/direct-flow/@target-ref[starts-with(., 'urn:fd:view:')])"/>

    <xsl:function name="m:ref" as="xs:string">
        <xsl:param name="ref" as="xs:string"/>
        <xsl:variable name="as-view" select="concat('urn:fd:view:', substring-after($ref, 'urn:fd:table:'))"/>
        <xsl:sequence select="if (starts-with($ref, 'urn:fd:table:') and $as-view = $view-refs) then $as-view else $ref"/>
    </xsl:function>

    <xsl:template match="/direct-flows-catalog">
        <direct-flows-merged>
            <xsl:for-each-group select="direct-flow" group-by="@id">
                <xsl:sort select="current-grouping-key()"/>
                <xsl:variable name="sample" select="current-group()[1]"/>
                <direct-flow id="{$sample/@id}"
                             source="{$sample/@source}"
                             target="{$sample/@target}"
                             operation="{$sample/@operation}"
                             derivation-rule="{$sample/@derivation-rule}"
                             resolution-status="{$sample/@resolution-status}"
                             occurrences="{count(current-group())}">
                    <xsl:copy-of select="$sample/@*[name() = ('language','artifact','procedure','schema','source-fqn','target-fqn','kind',
                                                                   'component','precision','catalog-rule','routine-ref')]"/>
                    <xsl:for-each select="$sample/(@source-ref | @target-ref)">
                        <xsl:attribute name="{name()}" select="m:ref(string(.))"/>
                    </xsl:for-each>
                    <xsl:for-each-group select="current-group()/evidence/@ref" group-by="string(.)">
                        <xsl:sort select="current-grouping-key()"/>
                        <evidence ref="{current-grouping-key()}"/>
                    </xsl:for-each-group>
                </direct-flow>
            </xsl:for-each-group>
        </direct-flows-merged>
    </xsl:template>
</xsl:stylesheet>
