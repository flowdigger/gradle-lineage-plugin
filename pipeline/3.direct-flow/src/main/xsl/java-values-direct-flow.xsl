<xsl:stylesheet version="3.0"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                xmlns:jv="urn:java-value-flow"
                xmlns:fd="urn:flowdigger:ref"
                exclude-result-prefixes="xs jv fd">
    <xsl:include href="fd-ref.xsl"/>
    <xsl:include href="java-catalog-flows.xsl"/>

    <xsl:param name="flow-catalog-uri" as="xs:string" select="''"/>
    <xsl:param name="component" as="xs:string" select="''"/>
    <!-- package=component pairs separated by ';' -->
    <xsl:param name="package-components" as="xs:string" select="''"/>
    <xsl:param name="default-schema" as="xs:string" select="''"/>

    <xsl:variable name="jv:catalog" as="element(rule)*"
                  select="if ($flow-catalog-uri ne '') then doc($flow-catalog-uri)/flow-catalog/rule else ()"/>

    <xsl:function name="jv:component" as="xs:string">
        <xsl:param name="owner" as="xs:string"/>
        <xsl:variable name="matches" as="xs:string*">
            <xsl:for-each select="tokenize($package-components, ';')[contains(., '=')]">
                <xsl:variable name="package" select="normalize-space(substring-before(., '='))"/>
                <xsl:if test="$owner eq $package or starts-with($owner, concat($package, '.'))">
                    <xsl:sequence select="concat(string-length($package), '|', normalize-space(substring-after(., '=')))"/>
                </xsl:if>
            </xsl:for-each>
        </xsl:variable>
        <xsl:variable name="best" select="reverse(sort($matches, (), function($m) { xs:integer(substring-before($m, '|')) }))[1]"/>
        <xsl:sequence select="if (exists($best)) then substring-after($best, '|') else $component"/>
    </xsl:function>

    <xsl:function name="jv:evidence" as="xs:string">
        <xsl:param name="method" as="element(method)"/>
        <xsl:param name="position" as="xs:string"/>
        <xsl:sequence select="concat($method/@source, '#L', substring-before(concat($position, ':'), ':'),
                if (contains($position, ':')) then concat('C', substring-after($position, ':')) else '')"/>
    </xsl:function>

    <xsl:template name="jv:direct-flow">
        <xsl:param name="source" as="xs:string"/>
        <xsl:param name="target" as="xs:string"/>
        <xsl:param name="operation" as="xs:string"/>
        <xsl:param name="status" as="xs:string"/>
        <xsl:param name="method" as="element(method)"/>
        <xsl:param name="position" as="xs:string"/>
        <xsl:param name="extra-evidence" as="xs:string*" select="()"/>
        <xsl:param name="kind" as="xs:string?" select="()"/>
        <xsl:param name="source-ref" as="xs:string?" select="fd:java-value-ref($source)"/>
        <xsl:param name="target-ref" as="xs:string?" select="fd:java-value-ref($target)"/>
        <xsl:param name="catalog-rule" as="xs:string?" select="()"/>
        <xsl:param name="precision" as="xs:string?" select="()"/>
        <xsl:param name="routine-ref" as="xs:string?" select="()"/>
        <direct-flow id="{string-join(('java', 'value', $operation, encode-for-uri($source),
                                        encode-for-uri($target), encode-for-uri(jv:evidence($method, $position))), '|')}"
                     source="{$source}" target="{$target}" language="java" operation="{$operation}"
                     derivation-rule="java.value.{$operation}" resolution-status="{$status}"
                     artifact="{$method/@source}">
            <xsl:if test="jv:component(string($method/@owner)) ne ''">
                <xsl:attribute name="component" select="jv:component(string($method/@owner))"/>
            </xsl:if>
            <xsl:if test="$fd:system-id ne ''">
                <xsl:attribute name="kind" select="($kind, fd:java-kind($operation))[1]"/>
                <xsl:if test="exists($source-ref)"><xsl:attribute name="source-ref" select="$source-ref"/></xsl:if>
                <xsl:if test="exists($target-ref)"><xsl:attribute name="target-ref" select="$target-ref"/></xsl:if>
                <xsl:if test="exists($routine-ref)"><xsl:attribute name="routine-ref" select="$routine-ref"/></xsl:if>
            </xsl:if>
            <xsl:if test="exists($catalog-rule)"><xsl:attribute name="catalog-rule" select="$catalog-rule"/></xsl:if>
            <xsl:if test="exists($precision)"><xsl:attribute name="precision" select="$precision"/></xsl:if>
            <xsl:for-each select="sort(distinct-values((jv:evidence($method, $position), $extra-evidence)))">
                <evidence ref="{.}"/>
            </xsl:for-each>
        </direct-flow>
    </xsl:template>

    <xsl:template name="jv:emit">
        <xsl:variable name="flows" as="element()*">
            <xsl:call-template name="jv:emit-flows"/>
        </xsl:variable>
        <xsl:for-each-group select="$flows[self::direct-flow]" group-by="@id">
            <xsl:sequence select="current-group()[1]"/>
        </xsl:for-each-group>
        <xsl:for-each-group select="$flows[self::diagnostic]" group-by="string-join((@code, @evidence, @call), '|')">
            <xsl:sequence select="current-group()[1]"/>
        </xsl:for-each-group>
    </xsl:template>

    <xsl:template name="jv:emit-flows">
        <xsl:variable name="methods" select="methods/method" as="element(method)*"/>
        <xsl:for-each select="$methods[not(@owned) or @owned = 'true']">
            <xsl:variable name="method" select="."/>
            <xsl:if test="exists($jv:catalog)">
                <xsl:call-template name="jv:entries">
                    <xsl:with-param name="method" select="$method"/>
                </xsl:call-template>
            </xsl:if>
            <xsl:for-each select="value-flows/value-flow">
                <xsl:call-template name="jv:direct-flow">
                    <xsl:with-param name="source" select="string(@source)"/>
                    <xsl:with-param name="target" select="string(@target)"/>
                    <xsl:with-param name="operation" select="string(@kind)"/>
                    <xsl:with-param name="status" select="string(@resolution-status)"/>
                    <xsl:with-param name="method" select="$method"/>
                    <xsl:with-param name="position" select="string(@line)"/>
                </xsl:call-template>
            </xsl:for-each>
            <xsl:for-each select="calls/call">
                <xsl:variable name="call" select="."/>
                <xsl:variable name="owner" select="jv:call-owner($call, $methods)"/>
                <xsl:variable name="callees" select="jv:callee($call, $methods)"/>
                <xsl:variable name="rule" select="if (empty($callees) and $owner ne '' and exists($jv:catalog))
                        then jv:rule($owner, string($call/@name), count($call/arguments/argument)) else ()"/>
                <xsl:variable name="result-used" select="$method/value-flows/value-flow/@source = $call/@result-id or
                        $method/calls/call/arguments/argument/read/@ref = $call/@result-id or
                        $method/calls/call/@receiver = $call/@result-id"/>
                <xsl:choose>
                    <xsl:when test="exists($rule)">
                        <xsl:call-template name="jv:catalog-call">
                            <xsl:with-param name="method" select="$method"/>
                            <xsl:with-param name="call" select="$call"/>
                            <xsl:with-param name="owner" select="$owner"/>
                            <xsl:with-param name="rule" select="$rule"/>
                        </xsl:call-template>
                    </xsl:when>
                    <xsl:when test="empty($callees)">
                        <xsl:call-template name="jv:direct-flow">
                            <xsl:with-param name="source" select="string($call/@receiver)"/>
                            <xsl:with-param name="target" select="concat('__unresolved__|', $call/@id, '|', $call/@name)"/>
                            <xsl:with-param name="operation" select="'call'"/>
                            <xsl:with-param name="status" select="'UNRESOLVED'"/>
                            <xsl:with-param name="method" select="$method"/>
                            <xsl:with-param name="position" select="string($call/@line)"/>
                        </xsl:call-template>
                        <xsl:if test="exists($jv:catalog) and $owner ne '' and not($owner = $jv:types/@name)">
                            <xsl:call-template name="jv:diagnostic">
                                <xsl:with-param name="code" select="'unmodeled-call'"/>
                                <xsl:with-param name="method" select="$method"/>
                                <xsl:with-param name="call" select="$call"/>
                                <xsl:with-param name="owner" select="$owner"/>
                            </xsl:call-template>
                        </xsl:if>
                        <xsl:for-each select="arguments/argument">
                            <xsl:variable name="target" select="concat('__unresolved__|', $call/@id, '|argument|', @position)"/>
                            <xsl:for-each select="read">
                                <xsl:call-template name="jv:direct-flow">
                                    <xsl:with-param name="source" select="string(@ref)"/>
                                    <xsl:with-param name="target" select="$target"/>
                                    <xsl:with-param name="operation" select="'argument'"/>
                                    <xsl:with-param name="status" select="'UNRESOLVED'"/>
                                    <xsl:with-param name="method" select="$method"/>
                                    <xsl:with-param name="position" select="string($call/@line)"/>
                                </xsl:call-template>
                            </xsl:for-each>
                        </xsl:for-each>
                        <xsl:if test="$result-used">
                            <xsl:call-template name="jv:direct-flow">
                                <xsl:with-param name="source" select="concat('__unresolved__|', $call/@id, '|return')"/>
                                <xsl:with-param name="target" select="string($call/@result-id)"/>
                                <xsl:with-param name="operation" select="'return'"/>
                                <xsl:with-param name="status" select="'UNRESOLVED'"/>
                                <xsl:with-param name="method" select="$method"/>
                                <xsl:with-param name="position" select="string($call/@line)"/>
                            </xsl:call-template>
                        </xsl:if>
                    </xsl:when>
                    <xsl:otherwise>
                        <xsl:for-each select="$callees">
                            <xsl:variable name="callee" select="."/>
                            <xsl:variable name="callee-evidence" select="jv:evidence($callee, string($callee/@line))"/>
                            <xsl:if test="exists($jv:catalog)">
                                <xsl:call-template name="jv:direct-flow">
                                    <xsl:with-param name="source" select="concat('java|', $method/@id)"/>
                                    <xsl:with-param name="target" select="concat('java|', $callee/@id)"/>
                                    <xsl:with-param name="operation" select="'invokes-method'"/>
                                    <xsl:with-param name="status" select="'APPROXIMATE'"/>
                                    <xsl:with-param name="method" select="$method"/>
                                    <xsl:with-param name="position" select="string($call/@line)"/>
                                    <xsl:with-param name="kind" select="'call'"/>
                                    <xsl:with-param name="source-ref" select="fd:ref('method', 'java', fd:java-member(string($method/@id)))"/>
                                    <xsl:with-param name="target-ref" select="fd:ref('method', 'java', fd:java-member(string($callee/@id)))"/>
                                </xsl:call-template>
                                <xsl:if test="$callee/@synthetic or $jv:types[@name = $callee/@owner]/@kind = 'record'">
                                    <xsl:for-each select="distinct-values($callee/value-flows/value-flow/@source
                                            [matches(., '^java\|[^|#]+\|field\|this\|[^|]+$')])">
                                        <xsl:call-template name="jv:direct-flow">
                                            <xsl:with-param name="source" select="string($call/@receiver)"/>
                                            <xsl:with-param name="target" select="."/>
                                            <xsl:with-param name="operation" select="'receiver-field'"/>
                                            <xsl:with-param name="status" select="'APPROXIMATE'"/>
                                            <xsl:with-param name="method" select="$method"/>
                                            <xsl:with-param name="position" select="string($call/@line)"/>
                                        </xsl:call-template>
                                    </xsl:for-each>
                                </xsl:if>
                            </xsl:if>
                            <xsl:for-each select="$call/arguments/argument">
                                <xsl:variable name="target" select="string($callee/parameters/parameter[@position = current()/@position]/@id)"/>
                                <xsl:for-each select="read">
                                    <xsl:call-template name="jv:direct-flow">
                                        <xsl:with-param name="source" select="string(@ref)"/>
                                        <xsl:with-param name="target" select="$target"/>
                                        <xsl:with-param name="operation" select="'argument'"/>
                                        <xsl:with-param name="status" select="if (@resolution-status = 'UNRESOLVED') then 'UNRESOLVED' else 'APPROXIMATE'"/>
                                        <xsl:with-param name="method" select="$method"/>
                                        <xsl:with-param name="position" select="string($call/@line)"/>
                                        <xsl:with-param name="extra-evidence" select="$callee-evidence"/>
                                    </xsl:call-template>
                                </xsl:for-each>
                            </xsl:for-each>
                            <xsl:if test="$result-used">
                                <xsl:call-template name="jv:direct-flow">
                                    <xsl:with-param name="source" select="string($callee/@return-id)"/>
                                    <xsl:with-param name="target" select="string($call/@result-id)"/>
                                    <xsl:with-param name="operation" select="'return'"/>
                                    <xsl:with-param name="status" select="'APPROXIMATE'"/>
                                    <xsl:with-param name="method" select="$method"/>
                                    <xsl:with-param name="position" select="string($call/@line)"/>
                                    <xsl:with-param name="extra-evidence" select="$callee-evidence"/>
                                </xsl:call-template>
                            </xsl:if>
                        </xsl:for-each>
                    </xsl:otherwise>
                </xsl:choose>
            </xsl:for-each>
        </xsl:for-each>
    </xsl:template>
</xsl:stylesheet>
