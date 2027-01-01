
wildbook.Model.Occurrence = wildbook.Model.BaseClass.extend({

	idAttribute: 'occurrenceID',

});



wildbook.Collection.Occurrences = wildbook.Collection.BaseClass.extend({
	model: wildbook.Model.Occurrence
});
