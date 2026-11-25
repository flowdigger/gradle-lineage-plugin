<?xml version="1.0" encoding="UTF-8"?>
<xsl:stylesheet version="3.0"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                xmlns:a="http://www.opengroup.org/xsd/archimate/3.0/"
                xmlns:err="http://www.w3.org/2005/xqt-errors"
                xmlns:f="urn:lineage:archimate"
                exclude-result-prefixes="xs xsi a err f">
    <xsl:output method="xml" indent="yes"/>
    <xsl:strip-space elements="*"/>

    <xsl:variable name="elements" select="/a:model/a:elements/a:element" as="element(a:element)*"/>
    <xsl:variable name="relationships" select="/a:model/a:relationships/a:relationship" as="element(a:relationship)*"/>
    <xsl:variable name="properties" select="/a:model/a:propertyDefinitions/a:propertyDefinition" as="element(a:propertyDefinition)*"/>

    <xsl:function name="f:type" as="xs:string">
        <xsl:param name="element" as="element()"/>
        <xsl:sequence select="lower-case(tokenize(string($element/@xsi:type), ':')[last()])"/>
    </xsl:function>

    <xsl:template match="/">
        <xsl:if test="not(a:model)">
            <xsl:sequence select="error(QName('urn:lineage:archimate', 'invalid-model'),
                    'Expected an ArchiMate Open Exchange model element.')"/>
        </xsl:if>
        <model>
            <xsl:for-each-group select="$elements" group-by="f:type(.)">
                <xsl:sort select="current-grouping-key()"/>
                <xsl:if test="current-grouping-key() = ''">
                    <xsl:sequence select="error(QName('urn:lineage:archimate', 'missing-type'),
                            concat('ArchiMate element ', current-group()[1]/@identifier, ' has no xsi:type.'))"/>
                </xsl:if>
                <xsl:element name="{current-grouping-key()}-group">
                    <xsl:apply-templates select="current-group()">
                        <xsl:sort select="a:name[1]"/>
                    </xsl:apply-templates>
                </xsl:element>
            </xsl:for-each-group>
        </model>
    </xsl:template>

    <xsl:template match="a:element">
        <xsl:variable name="element-id" select="string(@identifier)"/>
        <xsl:variable name="element-name" select="string(a:name[1])"/>
        <xsl:element name="{f:type(.)}">
            <xsl:attribute name="id" select="$element-id"/>
            <xsl:attribute name="name" select="$element-name"/>
            <xsl:if test="a:properties">
                <properties>
                    <xsl:for-each select="a:properties/a:property">
                        <property key="{$properties[@identifier = current()/@propertyDefinitionRef]/a:name[1]}">
                            <xsl:value-of select="a:value[1]"/>
                        </property>
                    </xsl:for-each>
                </properties>
            </xsl:if>
            <xsl:if test="$relationships[@source = $element-id]">
                <outgoing>
                    <xsl:for-each-group select="$relationships[@source = $element-id]" group-by="@target">
                        <xsl:sort select="current-grouping-key()"/>
                        <relation id="{current-group()[1]/@identifier}" target="{current-grouping-key()}"
                                  name="{$elements[@identifier = current-grouping-key()]/a:name[1]}"
                                  xtype="{string-join(distinct-values(current-group() ! f:type(.)), ',')}"/>
                    </xsl:for-each-group>
                </outgoing>
            </xsl:if>
            <xsl:if test="$relationships[@target = $element-id]">
                <incoming>
                    <xsl:for-each-group select="$relationships[@target = $element-id]" group-by="@source">
                        <xsl:sort select="current-grouping-key()"/>
                        <relation id="{current-group()[1]/@identifier}" source="{current-grouping-key()}"
                                  name="{$elements[@identifier = current-grouping-key()]/a:name[1]}"
                                  type="{string-join(distinct-values(current-group() ! f:type(.)), ',')}"/>
                    </xsl:for-each-group>
                </incoming>
            </xsl:if>
            <xsl:for-each select="a:documentation">
                <xsl:call-template name="documentation">
                    <xsl:with-param name="text" select="string(.)"/>
                    <xsl:with-param name="identity" select="concat($element-name, ' (', $element-id, ')')"/>
                </xsl:call-template>
            </xsl:for-each>
        </xsl:element>
    </xsl:template>

    <xsl:template name="documentation">
        <xsl:param name="text" as="xs:string"/>
        <xsl:param name="identity" as="xs:string"/>
        <xsl:choose>
            <xsl:when test="contains($text, '```xml')">
                <xsl:variable name="following" select="substring-after($text, '```xml')"/>
                <xsl:if test="not(contains($following, '```'))">
                    <xsl:sequence select="error(QName('urn:lineage:archimate', 'invalid-documentation'),
                            concat('Unclosed embedded XML in documentation for ', $identity))"/>
                </xsl:if>
                <doc><xsl:value-of select="substring-before($text, '```xml')"/></doc>
                <xsl:try>
                    <xsl:sequence select="parse-xml(substring-before($following, '```'))/*"/>
                    <xsl:catch>
                        <xsl:sequence select="error(QName('urn:lineage:archimate', 'invalid-documentation'),
                                concat('Malformed embedded XML in documentation for ', $identity, ': ', $err:description))"/>
                    </xsl:catch>
                </xsl:try>
                <xsl:if test="substring-after($following, '```') ne ''">
                    <xsl:call-template name="documentation">
                        <xsl:with-param name="text" select="substring-after($following, '```')"/>
                        <xsl:with-param name="identity" select="$identity"/>
                    </xsl:call-template>
                </xsl:if>
            </xsl:when>
            <xsl:otherwise>
                <doc><xsl:value-of select="$text"/></doc>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:template>
</xsl:stylesheet>
