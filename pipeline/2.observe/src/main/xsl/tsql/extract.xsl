<?xml version="1.0" encoding="UTF-8"?>
<xsl:stylesheet version="3.0"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                xmlns:f="urn:lineage:tsql"
                exclude-result-prefixes="xs f">
    <xsl:output method="xml" indent="yes"/>
    <xsl:strip-space elements="*"/>
    <xsl:mode on-no-match="shallow-skip"/>

    <xsl:function name="f:identifier" as="xs:string">
        <xsl:param name="node" as="element()?"/>
        <xsl:variable name="parts" as="xs:string*">
            <xsl:for-each select="$node//r[@name='id_']">
                <xsl:variable name="text" select="normalize-space(string-join(.//t ! normalize-space(.), ''))"/>
                <xsl:sequence select="lower-case(
                    if (starts-with($text, '[') and ends-with($text, ']'))
                    then replace(substring($text, 2, string-length($text) - 2), '\]\]', ']')
                    else if (starts-with($text, '&quot;') and ends-with($text, '&quot;'))
                    then replace(substring($text, 2, string-length($text) - 2), '&quot;&quot;', '&quot;')
                    else $text)"/>
            </xsl:for-each>
        </xsl:variable>
        <xsl:sequence select="string-join($parts[. ne ''], '.')"/>
    </xsl:function>

    <xsl:function name="f:line" as="xs:string">
        <xsl:param name="node" as="element()?"/>
        <xsl:sequence select="string(($node//t/@line)[1])"/>
    </xsl:function>

    <xsl:template match="/ast">
        <lineage>
            <xsl:copy-of select="@*"/>
            <xsl:for-each select=".//r[@name='create_or_alter_procedure']">
                <procedure name="{f:identifier(r[@name='func_proc_name_schema'][1])}" line="{f:line(.)}">
                    <xsl:apply-templates select=".//r[@name=('insert_statement', 'update_statement', 'merge_statement',
                            'delete_statement', 'execute_statement')]"/>
                </procedure>
            </xsl:for-each>
            <xsl:for-each select=".//r[@name='create_view']">
                <view name="{f:identifier(r[@name='simple_name'][1])}" line="{f:line(.)}">
                    <xsl:for-each-group select=".//r[@name='table_source_item']/r[@name='full_table_name']"
                                        group-by="f:identifier(.)">
                        <xsl:if test="current-grouping-key() ne ''">
                            <from name="{current-grouping-key()}"/>
                        </xsl:if>
                    </xsl:for-each-group>
                </view>
            </xsl:for-each>
        </lineage>
    </xsl:template>

    <xsl:template match="r[@name=('insert_statement', 'update_statement', 'merge_statement', 'delete_statement')]">
        <xsl:variable name="operation" select="substring-before(@name, '_statement')"/>
        <xsl:variable name="target" select="(r[@name='ddl_object']/r[@name='full_table_name'],
                r[@name='delete_statement_from']/r[@name='ddl_object']/r[@name='full_table_name'])[1]"/>
        <xsl:variable name="sources" select=".//r[@name='table_source_item']/r[@name='full_table_name']"/>
        <xsl:element name="{$operation}">
            <xsl:attribute name="line" select="f:line(.)"/>
            <to name="{f:identifier($target)}"/>
            <xsl:for-each-group select="$sources" group-by="f:identifier(.)">
                <xsl:if test="current-grouping-key() ne ''">
                    <from name="{current-grouping-key()}"/>
                </xsl:if>
            </xsl:for-each-group>
        </xsl:element>
        <xsl:if test="f:identifier($target) = '' or empty($sources)">
            <xsl:call-template name="unsupported">
                <xsl:with-param name="kind" select="concat($operation, '-without-resolved-table-source')"/>
            </xsl:call-template>
        </xsl:if>
    </xsl:template>

    <xsl:template match="r[@name='execute_statement']">
        <xsl:variable name="name" select="f:identifier((r[@name='execute_body']//r[@name='func_proc_name_server_database_schema'])[1])"/>
        <xsl:choose>
            <xsl:when test="$name ne ''">
                <call line="{f:line(.)}" procedure="{tokenize($name, '\.')[last()]}"
                      schema="{string-join(tokenize($name, '\.')[position() lt last()], '.')}"/>
            </xsl:when>
            <xsl:otherwise>
                <xsl:call-template name="unsupported">
                    <xsl:with-param name="kind" select="'dynamic-or-unresolved-exec'"/>
                </xsl:call-template>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:template>

    <xsl:template name="unsupported">
        <xsl:param name="kind" as="xs:string"/>
        <xsl:message select="concat('Unsupported T-SQL construct ', $kind, ' at ',
                /ast/@source, ':', f:line(.))"/>
        <diagnostic kind="{$kind}" line="{f:line(.)}" resolution-status="UNRESOLVED"/>
    </xsl:template>
</xsl:stylesheet>
