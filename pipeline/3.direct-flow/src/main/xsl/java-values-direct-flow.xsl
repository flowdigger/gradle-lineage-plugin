<xsl:stylesheet version="3.0"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                xmlns:jv="urn:java-value-flow"
                xmlns:fd="urn:flowdigger:ref"
                exclude-result-prefixes="xs jv fd">
    <xsl:include href="fd-ref.xsl"/>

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
        <direct-flow id="{string-join(('java', 'value', $operation, encode-for-uri($source),
                                        encode-for-uri($target), encode-for-uri(jv:evidence($method, $position))), '|')}"
                     source="{$source}" target="{$target}" language="java" operation="{$operation}"
                     derivation-rule="java.value.{$operation}" resolution-status="{$status}"
                     artifact="{$method/@source}">
            <xsl:if test="jv:component(string($method/@owner)) ne ''">
                <xsl:attribute name="component" select="jv:component(string($method/@owner))"/>
            </xsl:if>
            <xsl:if test="$fd:system-id ne ''">
                <xsl:attribute name="kind" select="fd:java-kind($operation)"/>
                <xsl:variable name="source-ref" select="fd:java-value-ref($source)"/>
                <xsl:variable name="target-ref" select="fd:java-value-ref($target)"/>
                <xsl:if test="exists($source-ref)"><xsl:attribute name="source-ref" select="$source-ref"/></xsl:if>
                <xsl:if test="exists($target-ref)"><xsl:attribute name="target-ref" select="$target-ref"/></xsl:if>
            </xsl:if>
            <xsl:for-each select="sort(distinct-values((jv:evidence($method, $position), $extra-evidence)))">
                <evidence ref="{.}"/>
            </xsl:for-each>
        </direct-flow>
    </xsl:template>

    <xsl:template name="jv:emit">
        <xsl:variable name="methods" select="methods/method" as="element(method)*"/>
        <xsl:for-each select="$methods[not(@owned) or @owned = 'true']">
            <xsl:variable name="method" select="."/>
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
                <xsl:variable name="candidates" select="$methods[@owner = $call/@owner and @name = $call/@name]
                        [count(parameters/parameter) = count($call/arguments/argument)]" as="element(method)*"/>
                <xsl:variable name="exact" as="element(method)*">
                    <xsl:for-each select="$candidates">
                        <xsl:variable name="candidate" select="."/>
                        <xsl:if test="every $argument in $call/arguments/argument satisfies
                                $argument/@type ne '' and
                                string($candidate/parameters/parameter[@position = $argument/@position]/@type)
                                = string($argument/@type)">
                            <xsl:sequence select="."/>
                        </xsl:if>
                    </xsl:for-each>
                </xsl:variable>
                <xsl:variable name="callee" select="if (count($candidates) = 1) then $candidates
                        else if (count($exact) = 1) then $exact else ()" as="element(method)?"/>
                <xsl:if test="empty($callee)">
                    <xsl:call-template name="jv:direct-flow">
                        <xsl:with-param name="source" select="string($call/@receiver)"/>
                        <xsl:with-param name="target" select="concat('__unresolved__|', $call/@id, '|', $call/@name)"/>
                        <xsl:with-param name="operation" select="'call'"/>
                        <xsl:with-param name="status" select="'UNRESOLVED'"/>
                        <xsl:with-param name="method" select="$method"/>
                        <xsl:with-param name="position" select="string($call/@line)"/>
                    </xsl:call-template>
                </xsl:if>
                <xsl:for-each select="arguments/argument">
                    <xsl:variable name="argument" select="."/>
                    <xsl:variable name="target" select="if ($callee)
                            then string($callee/parameters/parameter[@position = $argument/@position]/@id)
                            else concat('__unresolved__|', $call/@id, '|argument|', @position)"/>
                    <xsl:for-each select="read">
                        <xsl:call-template name="jv:direct-flow">
                            <xsl:with-param name="source" select="string(@ref)"/>
                            <xsl:with-param name="target" select="$target"/>
                            <xsl:with-param name="operation" select="'argument'"/>
                            <xsl:with-param name="status" select="if (empty($callee) or @resolution-status = 'UNRESOLVED')
                                    then 'UNRESOLVED' else 'APPROXIMATE'"/>
                            <xsl:with-param name="method" select="$method"/>
                            <xsl:with-param name="position" select="string($call/@line)"/>
                            <xsl:with-param name="extra-evidence" select="if ($callee) then jv:evidence($callee, string($callee/@line)) else ()"/>
                        </xsl:call-template>
                    </xsl:for-each>
                </xsl:for-each>
                <xsl:if test="$method/value-flows/value-flow/@source = $call/@result-id or
                              $method/calls/call/arguments/argument/read/@ref = $call/@result-id">
                    <xsl:call-template name="jv:direct-flow">
                        <xsl:with-param name="source" select="if ($callee) then string($callee/@return-id)
                                else concat('__unresolved__|', $call/@id, '|return')"/>
                        <xsl:with-param name="target" select="string($call/@result-id)"/>
                        <xsl:with-param name="operation" select="'return'"/>
                        <xsl:with-param name="status" select="if ($callee) then 'APPROXIMATE' else 'UNRESOLVED'"/>
                        <xsl:with-param name="method" select="$method"/>
                        <xsl:with-param name="position" select="string($call/@line)"/>
                        <xsl:with-param name="extra-evidence" select="if ($callee) then jv:evidence($callee, string($callee/@line)) else ()"/>
                    </xsl:call-template>
                </xsl:if>
            </xsl:for-each>
        </xsl:for-each>
    </xsl:template>
</xsl:stylesheet>
