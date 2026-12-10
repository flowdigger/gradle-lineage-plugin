<?xml version="1.0" encoding="utf-8"?>
<xsl:stylesheet version="3.0"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                xmlns:map="http://www.w3.org/2005/xpath-functions/map"
                xmlns:f="urn:stitch-lineage"
                exclude-result-prefixes="xs map f">
    <xsl:output method="xml" indent="yes" encoding="utf-8"/>
    <xsl:strip-space elements="*"/>

    <xsl:param name="table-index-uri" as="xs:string" select="''"/>
    <xsl:param name="configuration-uri" as="xs:string" select="''"/>
    <xsl:param name="application-uri" as="xs:string" select="''"/>

    <xsl:variable name="table-index-docs" as="document-node()*"
                  select="if (normalize-space($table-index-uri) ne '') then collection($table-index-uri) else ()"/>
    <xsl:variable name="declaration-docs" as="document-node()*"
                  select="(if ($configuration-uri ne '') then collection($configuration-uri) else (),
                           if ($application-uri ne '') then collection($application-uri) else ())"/>
    <xsl:variable name="table-name-to-schemas" as="map(xs:string, xs:string*)">
        <xsl:map>
            <xsl:for-each-group select="$table-index-docs//table[@name]" group-by="f:norm(@name)">
                <xsl:sort select="current-grouping-key()"/>
                <xsl:variable name="schemas" as="xs:string*"
                              select="sort(distinct-values(current-group()/ancestor::tables[1]/@schema ! normalize-space(.)[. ne '']))"/>
                <xsl:if test="current-grouping-key() ne '' and exists($schemas)">
                    <xsl:map-entry key="current-grouping-key()" select="$schemas"/>
                </xsl:if>
            </xsl:for-each-group>
        </xsl:map>
    </xsl:variable>

    <xsl:function name="f:norm" as="xs:string">
        <xsl:param name="value" as="xs:string?"/>
        <xsl:sequence select="lower-case(normalize-space($value))"/>
    </xsl:function>

    <xsl:function name="f:schemas-for-object" as="xs:string*">
        <xsl:param name="object-name" as="xs:string?"/>
        <xsl:variable name="key" as="xs:string" select="f:norm($object-name)"/>
        <xsl:sequence select="if ($key eq '' or not(map:contains($table-name-to-schemas, $key))) then () else $table-name-to-schemas($key)"/>
    </xsl:function>

    <xsl:function name="f:join-candidates" as="xs:string">
        <xsl:param name="values" as="xs:string*"/>
        <xsl:sequence select="string-join($values, '|')"/>
    </xsl:function>

    <xsl:function name="f:join-fqn-candidates" as="xs:string">
        <xsl:param name="object-name" as="xs:string?"/>
        <xsl:param name="schemas" as="xs:string*"/>
        <xsl:variable name="name" as="xs:string" select="normalize-space($object-name)"/>
        <xsl:sequence select="
            if ($name eq '' or empty($schemas)) then ''
            else string-join($schemas ! (if (starts-with(lower-case($name), concat(lower-case(.), '.')))
                    then $name else concat(., '.', $name)), '|')
        "/>
    </xsl:function>

    <xsl:function name="f:flow-endpoint" as="xs:string">
        <xsl:param name="flow" as="element(direct-flow)"/>
        <xsl:param name="side" as="xs:string"/>
        <xsl:variable name="name" select="normalize-space(string($flow/@*[local-name() = $side]))"/>
        <xsl:variable name="java-fqn" select="normalize-space(string($flow/@*[local-name() = concat($side, '-fqn')]))"/>
        <xsl:variable name="schema" select="f:norm($flow/@schema)"/>
        <xsl:sequence select="if ($flow/@language = 'sql' and $schema ne '' and $name ne '')
                then (if (starts-with(f:norm($name), concat($schema, '.'))) then f:norm($name)
                      else concat($schema, '.', f:norm($name)))
                else if ($flow/@language = 'java' and $java-fqn ne '') then $java-fqn else $name"/>
    </xsl:function>

    <!-- Typed refs (ADR-0014) are the join key when present; otherwise the legacy endpoint is used. -->
    <xsl:function name="f:join-key" as="xs:string">
        <xsl:param name="flow" as="element(direct-flow)"/>
        <xsl:param name="side" as="xs:string"/>
        <xsl:variable name="ref" select="normalize-space(string($flow/@*[local-name() = concat($side, '-ref')]))"/>
        <xsl:sequence select="if ($ref ne '') then $ref else f:flow-endpoint($flow, $side)"/>
    </xsl:function>

    <xsl:function name="f:ref-join" as="xs:boolean">
        <xsl:param name="left" as="element(direct-flow)"/>
        <xsl:param name="right" as="element(direct-flow)"/>
        <xsl:sequence select="normalize-space($left/@target-ref) ne '' and normalize-space($right/@source-ref) ne ''"/>
    </xsl:function>

    <xsl:function name="f:can-stitch" as="xs:boolean">
        <xsl:param name="left" as="element(direct-flow)"/>
        <xsl:param name="right" as="element(direct-flow)"/>
        <!-- Ref joins may cross languages but never mix relation kinds; dataflow never composes with call edges. -->
        <xsl:sequence select="if (f:ref-join($left, $right))
                then string($left/@kind) = string($right/@kind) and string($left/@kind) = ('dataflow', 'call')
                else if ($left/@language = 'sql' or $right/@language = 'sql')
                then $left/@language = 'sql' and $right/@language = 'sql'
                     and f:norm($left/@schema) ne '' and f:norm($left/@schema) = f:norm($right/@schema)
                else true()"/>
    </xsl:function>

    <xsl:function name="f:declared-endpoint" as="xs:string">
        <xsl:param name="schema" as="xs:string"/>
        <xsl:param name="object" as="xs:string"/>
        <xsl:sequence select="if (contains($object, '.') and not(starts-with($object, concat($schema, '.'))))
                then error(QName('urn:uniform-lineage', 'conflicting-declaration-schema'),
                           concat('Declared object ', $object, ' does not belong to schema ', $schema))
                else if (starts-with($object, concat($schema, '.'))) then $object
                else concat($schema, '.', $object)"/>
    </xsl:function>

    <xsl:template match="/direct-flows-merged">
        <xsl:variable name="sorted-direct-flows" as="element(direct-flow)*">
            <xsl:for-each select="direct-flow">
                <xsl:sort select="@id"/>
                <xsl:sequence select="."/>
            </xsl:for-each>
        </xsl:variable>
        <xsl:variable name="flows-by-source" as="map(xs:string, element(direct-flow)*)">
            <xsl:map>
                <xsl:for-each-group select="$sorted-direct-flows[normalize-space(@source) ne '']"
                                    group-by="f:join-key(., 'source')">
                    <xsl:map-entry key="current-grouping-key()" select="current-group()"/>
                </xsl:for-each-group>
            </xsl:map>
        </xsl:variable>
        <xsl:variable name="candidates" as="element(candidate)*">
            <xsl:for-each select="$declaration-docs//*[local-name() = 'transfer']
                    [parent::*[local-name() = ('class', 'distribution')]]">
                <xsl:variable name="source-schema" select="f:norm((@source-schema, ../@source-schema)[1])"/>
                <xsl:variable name="target-schema" select="f:norm((@target-schema, ../@target-schema)[1])"/>
                <xsl:variable name="source-table" select="f:norm(@source-table)"/>
                <xsl:variable name="target-table" select="f:norm(@target-table)"/>
                <xsl:variable name="class-code" select="string((../@class-code, ../@class)[1])"/>
                <candidate source-schema="{$source-schema}" target-schema="{$target-schema}"
                           source-table="{$source-table}" target-table="{$target-table}"
                           class-code="{$class-code}"
                           application="{string(ancestor::applicationcomponent[1]/@name)}"
                           ref="{concat(string((document-uri(root(.)), base-uri(.))[1]), '#distribution/',
                                        encode-for-uri($class-code), '/', encode-for-uri($source-table),
                                        '/', encode-for-uri($target-table))}">
                    <xsl:copy-of select="evidence"/>
                </candidate>
            </xsl:for-each>
        </xsl:variable>
        <xsl:variable name="declared-links" as="element(declared-link)*">
            <xsl:for-each-group select="$candidates[@source-schema ne '' and @target-schema ne ''
                    and @source-table ne '' and @target-table ne '']"
                    group-by="string-join((@class-code, @source-schema, @source-table, @target-schema, @target-table)
                                          ! encode-for-uri(string(.)), '|')">
                <xsl:sort select="current-grouping-key()"/>
                <xsl:variable name="source" select="f:declared-endpoint(string(@source-schema), string(@source-table))"/>
                <xsl:variable name="target" select="f:declared-endpoint(string(@target-schema), string(@target-table))"/>
                <xsl:variable name="source-resolved"
                              select="some $flow in $sorted-direct-flows satisfies
                                      (f:flow-endpoint($flow, 'source'), f:flow-endpoint($flow, 'target')) = $source"/>
                <xsl:variable name="target-resolved"
                              select="some $flow in $sorted-direct-flows satisfies
                                      (f:flow-endpoint($flow, 'source'), f:flow-endpoint($flow, 'target')) = $target"/>
                <declared-link id="declared|{current-grouping-key()}" source="{$source}" target="{$target}"
                               source-schema="{@source-schema}" target-schema="{@target-schema}"
                               source-resolution="{if ($source-resolved) then 'RESOLVED' else 'UNRESOLVED'}"
                               target-resolution="{if ($target-resolved) then 'RESOLVED' else 'UNRESOLVED'}"
                               resolution-status="{if ($source-resolved and $target-resolved) then 'DECLARED' else 'UNRESOLVED'}"
                               class-code="{@class-code}"
                               applications="{string-join(sort(distinct-values(current-group()/@application[. ne ''])), '|')}">
                    <xsl:for-each select="sort(distinct-values(current-group()/(@ref | evidence/@ref) ! string(.)))">
                        <evidence ref="{.}"/>
                    </xsl:for-each>
                </declared-link>
            </xsl:for-each-group>
        </xsl:variable>
        <stitched-lineage>
            <stitched-flows>
                <xsl:for-each select="$sorted-direct-flows">
                    <xsl:variable name="source-name" as="xs:string" select="f:flow-endpoint(., 'source')"/>
                    <xsl:variable name="target-name" as="xs:string" select="f:flow-endpoint(., 'target')"/>
                    <xsl:variable name="source-schemas" as="xs:string*"
                                  select="if (@language = 'sql' and normalize-space(@schema) ne '') then string(@schema)
                                          else f:schemas-for-object($source-name)"/>
                    <xsl:variable name="target-schemas" as="xs:string*"
                                  select="if (@language = 'sql' and normalize-space(@schema) ne '') then string(@schema)
                                          else f:schemas-for-object($target-name)"/>
                    <stitched-flow id="{concat('stitched|', @id)}"
                                   direct-flow-id="{@id}"
                                   source="{$source-name}"
                                   target="{$target-name}"
                                   source-schema-candidates="{f:join-candidates($source-schemas)}"
                                   target-schema-candidates="{f:join-candidates($target-schemas)}"
                                   source-fqn-candidates="{f:join-fqn-candidates($source-name, $source-schemas)}"
                                   target-fqn-candidates="{f:join-fqn-candidates($target-name, $target-schemas)}"
                                   operation="{@operation}"
                                   resolution-status="{@resolution-status}">
                        <xsl:copy-of select="@kind | @source-ref | @target-ref"/>
                        <xsl:copy-of select="evidence"/>
                    </stitched-flow>
                </xsl:for-each>
            </stitched-flows>
            <declared-links><xsl:sequence select="$declared-links"/></declared-links>
            <declaration-diagnostics>
                <xsl:for-each select="$candidates[not(@source-schema ne '' and @target-schema ne ''
                        and @source-table ne '' and @target-table ne '')]">
                    <unresolved-declaration class-code="{@class-code}" source-schema="{@source-schema}"
                                            source-table="{@source-table}" target-schema="{@target-schema}"
                                            target-table="{@target-table}" resolution-status="UNRESOLVED">
                        <evidence ref="{@ref}"/>
                    </unresolved-declaration>
                </xsl:for-each>
                <xsl:for-each select="$declaration-docs//distribution[@resolution-status = 'UNRESOLVED' and not(transfer)]">
                    <unresolved-declaration class-code="{@class-code}" resolution-status="UNRESOLVED"
                                            reason="missing-distribution-configuration">
                        <evidence ref="{concat(string((document-uri(root(.)), base-uri(.))[1]),
                                                '#distribution/', encode-for-uri(@class-code))}"/>
                    </unresolved-declaration>
                </xsl:for-each>
            </declaration-diagnostics>
            <stitch-links>
                <xsl:for-each select="$sorted-direct-flows">
                    <xsl:variable name="left" select="."/>
                    <xsl:variable name="target" select="f:join-key($left, 'target')"/>
                    <xsl:variable name="matches" as="element(direct-flow)*"
                                  select="if ($target ne '' and map:contains($flows-by-source, $target))
                                          then $flows-by-source($target)[f:can-stitch($left, .)]
                                          else ()"/>
                    <xsl:for-each select="$matches">
                        <stitch-link from-direct-flow-id="{$left/@id}"
                                     to-direct-flow-id="{@id}"
                                     evidence-kind="{if (f:ref-join($left, .)) then concat('typed-ref-', @kind)
                                                     else 'fqn-or-schema-exact-match'}"
                                     evidence-value="{$target}"/>
                    </xsl:for-each>
                </xsl:for-each>
                <xsl:for-each select="$declared-links">
                    <xsl:variable name="declaration" select="."/>
                    <xsl:for-each select="$sorted-direct-flows[f:flow-endpoint(., 'target') = $declaration/@source]">
                        <xsl:variable name="left" select="."/>
                        <xsl:for-each select="$sorted-direct-flows[f:flow-endpoint(., 'source') = $declaration/@target]">
                            <stitch-link from-direct-flow-id="{$left/@id}" to-direct-flow-id="{@id}"
                                         evidence-kind="declared-distribution"
                                         evidence-value="{$declaration/@source} -&gt; {$declaration/@target}"
                                         declaration-id="{$declaration/@id}"/>
                        </xsl:for-each>
                    </xsl:for-each>
                </xsl:for-each>
            </stitch-links>
        </stitched-lineage>
    </xsl:template>
</xsl:stylesheet>
