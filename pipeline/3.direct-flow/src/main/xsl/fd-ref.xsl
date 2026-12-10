<?xml version="1.0" encoding="UTF-8"?>
<!--
  Canonical typed stitching references (ADR-0014):
    urn:fd:<kind>:<system-id>:<namespace>:<path>
  Refs are only emitted when the system-id parameter is non-empty.
-->
<xsl:stylesheet version="3.0"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                xmlns:fd="urn:flowdigger:ref"
                exclude-result-prefixes="xs fd">

    <xsl:param name="system-id" as="xs:string" select="''"/>

    <xsl:variable name="fd:system-id" as="xs:string" select="normalize-space($system-id)"/>

    <!-- Percent-encode a component while keeping structural path delimiters readable. -->
    <xsl:function name="fd:enc" as="xs:string">
        <xsl:param name="value" as="xs:string?"/>
        <xsl:variable name="encoded" select="encode-for-uri(string($value))"/>
        <xsl:sequence select="fold-left(
                (['%28', '('], ['%29', ')'], ['%2C', ','], ['%23', '#'], ['%5B', '['], ['%5D', ']'],
                 ['%3C', '&lt;'], ['%3E', '&gt;'], ['%24', '$'], ['%2F', '/'], ['%40', '@']),
                $encoded, function($acc, $pair) { replace($acc, $pair(1), $pair(2), 'q') })"/>
    </xsl:function>

    <xsl:function name="fd:ref" as="xs:string?">
        <xsl:param name="kind" as="xs:string"/>
        <xsl:param name="namespace" as="xs:string"/>
        <xsl:param name="path" as="xs:string"/>
        <xsl:sequence select="if ($fd:system-id eq '' or $namespace eq '' or $path eq '') then ()
                else string-join(('urn:fd', $kind, $fd:system-id, fd:enc($namespace), fd:enc($path)), ':')"/>
    </xsl:function>

    <!-- Unquoted SQL identifiers fold to lowercase; quoted identifiers keep exact content. -->
    <xsl:function name="fd:sql-ident" as="xs:string">
        <xsl:param name="value" as="xs:string?"/>
        <xsl:variable name="v" select="normalize-space($value)"/>
        <xsl:variable name="parts" as="xs:string*">
            <xsl:analyze-string select="$v" regex="&quot;([^&quot;]*)&quot;|([^.&quot;]+)">
                <xsl:matching-substring>
                    <xsl:sequence select="if (regex-group(1) ne '') then regex-group(1) else lower-case(regex-group(2))"/>
                </xsl:matching-substring>
            </xsl:analyze-string>
        </xsl:variable>
        <xsl:sequence select="string-join($parts, '.')"/>
    </xsl:function>

    <!-- Strip a leading "<schema>." qualifier when it matches the namespace. -->
    <xsl:function name="fd:sql-object" as="xs:string">
        <xsl:param name="schema" as="xs:string"/>
        <xsl:param name="object" as="xs:string?"/>
        <xsl:variable name="name" select="fd:sql-ident($object)"/>
        <xsl:sequence select="if (starts-with($name, concat($schema, '.'))) then substring-after($name, concat($schema, '.'))
                else $name"/>
    </xsl:function>

    <xsl:function name="fd:sql-ref" as="xs:string?">
        <xsl:param name="kind" as="xs:string"/>
        <xsl:param name="schema" as="xs:string"/>
        <xsl:param name="object" as="xs:string?"/>
        <xsl:variable name="ns" select="fd:sql-ident($schema)"/>
        <xsl:sequence select="fd:ref($kind, $ns, fd:sql-object($ns, $object))"/>
    </xsl:function>

    <!-- demo.Worker#work(java.lang.String) -> demo.Worker.work(java.lang.String) -->
    <xsl:function name="fd:java-member" as="xs:string">
        <xsl:param name="method-id" as="xs:string"/>
        <xsl:sequence select="replace($method-id, '#', '.', 'q')"/>
    </xsl:function>

    <xsl:function name="fd:java-class-ref" as="xs:string?">
        <xsl:param name="fqn" as="xs:string?"/>
        <xsl:sequence select="if (starts-with(string($fqn), '__unresolved__')) then ()
                else fd:ref('class', 'java', normalize-space($fqn))"/>
    </xsl:function>

    <!--
      Map Java value ids from the observe phase to typed refs. Ids without a stable
      identity (call results, literals, receivers, unresolved) return the empty sequence.
    -->
    <xsl:function name="fd:java-value-ref" as="xs:string?">
        <xsl:param name="id" as="xs:string?"/>
        <xsl:variable name="v" select="string($id)"/>
        <xsl:choose>
            <xsl:when test="$fd:system-id eq '' or not(starts-with($v, 'java|'))"/>
            <xsl:when test="matches($v, '^java\|[^|#]+\|field\|(this|static)\|[^|]+$')">
                <xsl:variable name="p" select="tokenize($v, '\|')"/>
                <xsl:sequence select="fd:ref('field', 'java', concat($p[2], '.', $p[5]))"/>
            </xsl:when>
            <xsl:when test="matches($v, '^java\|[^|#]+\|field\|receiver=[^|]*\|[^|]+$')">
                <xsl:variable name="p" select="tokenize($v, '\|')"/>
                <xsl:sequence select="fd:ref('field', 'java', concat($p[2], '.', $p[5]))"/>
            </xsl:when>
            <xsl:when test="matches($v, '^java\|[^|]+#[^|]+\|param\|[0-9]+\|[^|]*$')">
                <xsl:variable name="p" select="tokenize($v, '\|')"/>
                <xsl:sequence select="fd:ref('param', 'java',
                        concat(fd:java-member($p[2]), '#', xs:integer($p[4]) - 1))"/>
            </xsl:when>
            <xsl:when test="matches($v, '^java\|[^|]+#[^|]+\|return$')">
                <xsl:sequence select="fd:ref('return', 'java', fd:java-member(tokenize($v, '\|')[2]))"/>
            </xsl:when>
            <xsl:when test="matches($v, '^java\|[^|]+#[^|]+\|local\|[^|]+$')">
                <xsl:variable name="p" select="tokenize($v, '\|')"/>
                <xsl:sequence select="fd:ref('local', 'java', concat(fd:java-member($p[2]), '#', $p[4]))"/>
            </xsl:when>
        </xsl:choose>
    </xsl:function>

    <xsl:function name="fd:java-kind" as="xs:string">
        <xsl:param name="operation" as="xs:string"/>
        <xsl:sequence select="if ($operation = ('call', 'invokes', 'instantiates')) then 'call' else 'dataflow'"/>
    </xsl:function>
</xsl:stylesheet>
