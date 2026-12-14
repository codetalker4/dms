using Distribution.Api;
using Xunit;

public class DomainTests
{
    public static IEnumerable<object[]> PriceCases => new[]
    {
        new object[]{100m,null!,null!,100m},
        new object[]{100m,90m,null!,90m},
        new object[]{100m,90m,80m,80m}
    };
    [Theory]
    [MemberData(nameof(PriceCases))]
    public void PricePrecedence(decimal standard,decimal? standing,decimal? supplied,decimal expected)
        =>Assert.Equal(expected,PriceResolver.Resolve(standard,standing,supplied));

    [Theory]
    [InlineData("9876543210","+919876543210")]
    [InlineData("+91 98765 43210","+919876543210")]
    public void IndianPhoneNormalization(string input,string expected)=>Assert.Equal(expected,StoreEndpoints.NormalizePhone(input));

    [Fact]
    public void SkuIsUppercaseAndCannotBeChanged()
    {
        var product=new Product("sku_1");Assert.Equal("SKU_1",product.Sku);
        Assert.False(typeof(Product).GetProperty(nameof(Product.Sku))!.SetMethod!.IsPublic);
    }
}
