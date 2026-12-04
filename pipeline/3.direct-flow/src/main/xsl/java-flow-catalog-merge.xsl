<xsl:stylesheet version="3.0"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                xmlns:fc="urn:flowdigger:flow-catalog"
                exclude-result-prefixes="xs fc">
    <!--
      Merges consumer flow catalogs over the built-in catalog (input document) and normalizes rules.
      catalog-uris: whitespace separated absolute URIs, applied in order; a later rule with the same id replaces an earlier one.
    -->
    <xsl:param name="catalog-uris" as="xs:string" select="''"/>
    <xsl:output method="xml" indent="yes"/>

    <xsl:variable name="roles" select="('entry', 'source', 'sink', 'passthrough', 'sql-carrier', 'proc-call', 'ignore')"/>
    <xsl:variable name="method-pattern" select="'^([A-Za-z_$][\w$]*(\.[A-Za-z_$][\w$]*)*)\.([A-Za-z_$][\w$]*(\|[A-Za-z_$][\w$]*)*)\(([^()]*)\)$'"/>

    <xsl:function name="fc:fail">
        <xsl:param name="message" as="xs:string"/>
        <xsl:sequence select="error(QName('urn:flowdigger:flow-catalog', 'fc:invalid-catalog'), concat('Invalid flow catalog: ', $message))"/>
    </xsl:function>

    <xsl:function name="fc:validate" as="element(rule)*">
        <xsl:param name="catalog" as="document-node()"/>
        <xsl:param name="origin" as="xs:string"/>
        <xsl:variable name="rules" select="$catalog/flow-catalog/rule"/>
        <xsl:if test="empty($catalog/flow-catalog)">
            <xsl:sequence select="fc:fail(concat($origin, ' has no flow-catalog root element.'))"/>
        </xsl:if>
        <xsl:for-each-group select="$rules" group-by="string(@id)">
            <xsl:if test="current-grouping-key() eq ''">
                <xsl:sequence select="fc:fail(concat($origin, ' contains a rule without id.'))"/>
            </xsl:if>
            <xsl:if test="count(current-group()) gt 1">
                <xsl:sequence select="fc:fail(concat('duplicate rule id ''', current-grouping-key(), ''' in ', $origin, '.'))"/>
            </xsl:if>
        </xsl:for-each-group>
        <xsl:for-each select="$rules">
            <xsl:if test="not(@role = $roles)">
                <xsl:sequence select="fc:fail(concat('rule ''', @id, ''' in ', $origin, ' has unknown role ''', @role, '''.'))"/>
            </xsl:if>
            <xsl:if test="@role = ('entry', 'source') and not(normalize-space(@annotation)) and not(normalize-space(@method))">
                <xsl:sequence select="fc:fail(concat('rule ''', @id, ''' in ', $origin, ' needs an annotation or method.'))"/>
            </xsl:if>
            <xsl:if test="not(@role = ('entry', 'source')) and not(normalize-space(@method))">
                <xsl:sequence select="fc:fail(concat('rule ''', @id, ''' in ', $origin, ' needs a method.'))"/>
            </xsl:if>
            <xsl:if test="@method and not(matches(normalize-space(@method), $method-pattern))">
                <xsl:sequence select="fc:fail(concat('rule ''', @id, ''' in ', $origin, ' has malformed method ''', @method, '''.'))"/>
            </xsl:if>
            <xsl:if test="@priority and not(@priority castable as xs:integer)">
                <xsl:sequence select="fc:fail(concat('rule ''', @id, ''' in ', $origin, ' has non-integer priority.'))"/>
            </xsl:if>
            <xsl:if test="@sql-arg and not(@sql-arg castable as xs:nonNegativeInteger)">
                <xsl:sequence select="fc:fail(concat('rule ''', @id, ''' in ', $origin, ' has invalid sql-arg.'))"/>
            </xsl:if>
            <xsl:if test="@bind-args and not(matches(@bind-args, '^\d+\.\.(\d+|\*)$'))">
                <xsl:sequence select="fc:fail(concat('rule ''', @id, ''' in ', $origin, ' has invalid bind-args.'))"/>
            </xsl:if>
            <xsl:sequence select="."/>
        </xsl:for-each>
    </xsl:function>

    <xsl:function name="fc:normalize" as="element(rule)">
        <xsl:param name="rule" as="element(rule)"/>
        <xsl:param name="origin" as="xs:string"/>
        <xsl:variable name="method" select="normalize-space($rule/@method)"/>
        <rule>
            <xsl:copy-of select="$rule/@*"/>
            <xsl:attribute name="priority" select="if ($rule/@priority) then xs:integer($rule/@priority) else 0"/>
            <xsl:attribute name="origin" select="$origin"/>
            <xsl:if test="$method ne ''">
                <xsl:analyze-string select="$method" regex="{$method-pattern}">
                    <xsl:matching-substring>
                        <xsl:variable name="args" select="tokenize(normalize-space(regex-group(5)), '\s*,\s*')[. ne '']"/>
                        <xsl:attribute name="owner" select="regex-group(1)"/>
                        <xsl:attribute name="names" select="string-join(tokenize(regex-group(3), '\|'), ' ')"/>
                        <xsl:attribute name="min-args" select="count($args[. ne '*'])"/>
                        <xsl:attribute name="max-args" select="if ($args = '*') then -1 else count($args)"/>
                    </xsl:matching-substring>
                </xsl:analyze-string>
            </xsl:if>
        </rule>
    </xsl:function>

    <xsl:function name="fc:overlaps" as="xs:boolean">
        <xsl:param name="a" as="element(rule)"/>
        <xsl:param name="b" as="element(rule)"/>
        <xsl:sequence select="if ($a/@annotation and $b/@annotation)
                then string($a/@annotation) eq string($b/@annotation)
                else exists($a/@owner) and exists($b/@owner) and string($a/@owner) eq string($b/@owner)
                    and tokenize($a/@names) = tokenize($b/@names)
                    and (xs:integer($b/@max-args) lt 0 or xs:integer($a/@min-args) le xs:integer($b/@max-args))
                    and (xs:integer($a/@max-args) lt 0 or xs:integer($b/@min-args) le xs:integer($a/@max-args))"/>
    </xsl:function>

    <xsl:template match="/">
        <xsl:variable name="layers" as="element(layer)*">
            <layer origin="built-in">
                <xsl:sequence select="fc:validate(., 'built-in catalog') ! fc:normalize(., 'built-in')"/>
            </layer>
            <xsl:for-each select="tokenize(normalize-space($catalog-uris), ' ')[. ne '']">
                <xsl:if test="not(doc-available(.))">
                    <xsl:sequence select="fc:fail(concat('cannot read ', .))"/>
                </xsl:if>
                <xsl:variable name="uri" select="."/>
                <layer origin="{$uri}">
                    <xsl:sequence select="fc:validate(doc($uri), $uri) ! fc:normalize(., $uri)"/>
                </layer>
            </xsl:for-each>
        </xsl:variable>
        <xsl:variable name="rules" as="element(rule)*">
            <xsl:for-each-group select="$layers/rule" group-by="string(@id)">
                <xsl:sequence select="current-group()[last()]"/>
            </xsl:for-each-group>
        </xsl:variable>
        <xsl:for-each select="$rules">
            <xsl:variable name="rule" select="."/>
            <xsl:variable name="clash" select="$rules[. &lt;&lt; $rule][@priority = $rule/@priority][fc:overlaps(., $rule)][1]"/>
            <xsl:if test="$clash">
                <xsl:sequence select="fc:fail(concat('rules ''', $clash/@id, ''' and ''', $rule/@id,
                        ''' match the same calls with equal priority ', $rule/@priority, '; set distinct priorities.'))"/>
            </xsl:if>
        </xsl:for-each>
        <flow-catalog version="1">
            <xsl:for-each select="$rules">
                <xsl:sort select="@id"/>
                <xsl:sequence select="."/>
            </xsl:for-each>
        </flow-catalog>
    </xsl:template>
</xsl:stylesheet>
