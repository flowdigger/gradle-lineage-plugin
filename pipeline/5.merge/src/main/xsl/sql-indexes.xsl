<?xml version="1.0" encoding="UTF-8"?>
<xsl:stylesheet version="3.0"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                xmlns:map="http://www.w3.org/2005/xpath-functions/map"
                xmlns:f="urn:lineage:sql-indexes"
                exclude-result-prefixes="xs map f">
    <xsl:output method="xml" indent="yes"/>
    <xsl:strip-space elements="*"/>
    <xsl:mode name="compare" on-no-match="shallow-copy"/>

    <xsl:param name="input-uri" as="xs:string" required="yes"/>
    <xsl:param name="collection-base-uri" as="xs:string" required="yes"/>
    <xsl:param name="configuration-uri" as="xs:string" required="yes"/>
    <xsl:param name="select-pattern" as="xs:string" select="'*.xir'"/>

    <xsl:template match="@line | @column" mode="compare"/>

    <xsl:function name="f:schema" as="xs:string">
        <xsl:param name="definition" as="element()"/>
        <xsl:sequence select="lower-case(normalize-space(($definition/@schema, $definition/ancestor::lineage/@schema)[1]))"/>
    </xsl:function>

    <xsl:function name="f:definition" as="element()">
        <xsl:param name="node" as="element()"/>
        <xsl:apply-templates select="$node" mode="compare"/>
    </xsl:function>

    <xsl:function name="f:asset" as="xs:string">
        <xsl:param name="configuration" as="element(source)*"/>
        <xsl:param name="key" as="xs:string"/>
        <xsl:param name="schema" as="xs:string"/>
        <xsl:variable name="values" select="distinct-values($configuration/@*[name() = $key] ! string(.))"/>
        <xsl:if test="count($values) ne 1 or $values[1] = ''">
            <xsl:sequence select="error(QName('urn:lineage:sql-indexes', 'conflicting-assets'),
                    concat('SQL schema ', $schema, ' has missing or conflicting ', $key, ' assets: ',
                           string-join($values, ', ')))"/>
        </xsl:if>
        <xsl:sequence select="$values[1]"/>
    </xsl:function>

    <xsl:function name="f:run" as="document-node()">
        <xsl:param name="stylesheet" as="xs:string"/>
        <xsl:param name="seed" as="xs:string"/>
        <xsl:param name="parameters" as="map(xs:QName, item()*)"/>
        <xsl:sequence select="transform(map {
            'stylesheet-location': $stylesheet,
            'source-node': doc($seed),
            'stylesheet-params': $parameters,
            'delivery-format': 'document'
        })?output"/>
    </xsl:function>

    <xsl:template match="/">
        <xsl:variable name="docs" select="collection($input-uri)/lineage" as="element(lineage)*"/>
        <xsl:variable name="definitions" select="$docs/(.//procedure | view)" as="element()*"/>
        <xsl:variable name="configuration" select="doc($configuration-uri)/sources/source" as="element(source)*"/>
        <xsl:if test="exists($docs[not(normalize-space(@source-set))]) or exists($definitions[f:schema(.) = ''])">
            <xsl:sequence select="error(QName('urn:lineage:sql-indexes', 'missing-domain'),
                    'Every SQL observation must declare source-set and each definition must declare a schema.')"/>
        </xsl:if>
        <xsl:for-each-group select="$definitions"
                            group-by="string-join((f:schema(.),
                                    local-name(), lower-case(@name)), '|')">
            <xsl:variable name="key" select="current-grouping-key()"/>
            <xsl:if test="exists(current-group()[@signature]) and exists(current-group()[not(@signature)])">
                <xsl:sequence select="error(QName('urn:lineage:sql-indexes', 'conflicting-definition'),
                        concat('Conflicting SQL definitions for ', $key, ': missing overload signature; observations: ',
                               string-join(distinct-values(current-group() ! string(base-uri(.))), ', ')))"/>
            </xsl:if>
            <xsl:for-each-group select="current-group()" group-by="string(@signature)">
                <xsl:variable name="first" select="f:definition(current-group()[1])"/>
                <xsl:if test="some $definition in tail(current-group()) satisfies
                        not(deep-equal($first, f:definition($definition)))">
                    <xsl:sequence select="error(QName('urn:lineage:sql-indexes', 'conflicting-definition'),
                            concat('Conflicting SQL definitions for ', $key,
                                   if (current-grouping-key() ne '') then concat(' signature ', current-grouping-key()) else '',
                                   ' from ', string-join(distinct-values(current-group()/ancestor::lineage/@source-set), ', '),
                                   '; observations: ', string-join(distinct-values(current-group() ! string(base-uri(.))), ', ')))"/>
                </xsl:if>
            </xsl:for-each-group>
        </xsl:for-each-group>
        <sql-indices>
            <xsl:for-each-group select="$definitions" group-by="f:schema(.)">
                <xsl:sort select="current-grouping-key()"/>
                <xsl:variable name="schema" select="current-grouping-key()"/>
                <xsl:variable name="keys" select="distinct-values(current-group()/ancestor::lineage/@source-set)"/>
                <xsl:variable name="assets" select="$configuration[@key = $keys]" as="element(source)*"/>
                <xsl:if test="count(distinct-values($assets/@key)) ne count($keys)">
                    <xsl:sequence select="error(QName('urn:lineage:sql-indexes', 'missing-source'),
                            concat('Missing SQL index configuration for schema ', $schema))"/>
                </xsl:if>
                <xsl:variable name="common" select="map {
                        QName('', 'input-uri'): $input-uri,
                        QName('', 'schema-name'): $schema
                    }"/>
                <xsl:result-document href="table-index.{$schema}.xml">
                    <xsl:sequence select="f:run(f:asset($assets, 'tableIndex', $schema),
                            f:asset($assets, 'tableSeed', $schema), $common)/*"/>
                </xsl:result-document>
                <xsl:result-document href="call-tree.{$schema}.xml">
                    <xsl:sequence select="f:run(f:asset($assets, 'callTree', $schema),
                            f:asset($assets, 'callTreeSeed', $schema), $common)/*"/>
                </xsl:result-document>
                <xsl:result-document href="procedure.{$schema}.xml">
                    <xsl:sequence select="f:run(f:asset($assets, 'procedureIndex', $schema),
                            f:asset($assets, 'procedureSeed', $schema), map {
                                QName('', 'collection'): $collection-base-uri,
                                QName('', 'schema'): $schema,
                                QName('', 'select-pattern'): $select-pattern
                            })/*"/>
                </xsl:result-document>
                <schema name="{$schema}" source-count="{count(current-group())}"/>
            </xsl:for-each-group>
        </sql-indices>
    </xsl:template>
</xsl:stylesheet>
